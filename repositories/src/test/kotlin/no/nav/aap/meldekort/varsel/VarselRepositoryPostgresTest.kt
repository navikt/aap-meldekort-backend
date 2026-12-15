package no.nav.aap.meldekort.varsel

import no.nav.aap.Ident
import no.nav.aap.Periode
import no.nav.aap.kelvin.KelvinSakRepository
import no.nav.aap.kelvin.KelvinSakRepositoryPostgres
import no.nav.aap.kelvin.KelvinSakStatus
import no.nav.aap.komponenter.dbconnect.transaction
import no.nav.aap.komponenter.dbtest.TestDataSource
import no.nav.aap.sak.Fagsaknummer
import no.nav.aap.varsel.TypeVarsel
import no.nav.aap.varsel.TypeVarselOm
import no.nav.aap.varsel.Varsel
import no.nav.aap.varsel.VarselId
import no.nav.aap.varsel.VarselRepositoryPostgres
import no.nav.aap.varsel.VarselStatus
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.assertThrows
import java.time.Clock

class VarselRepositoryPostgresTest {

    private lateinit var dataSource: TestDataSource

    @BeforeEach
    fun setUp() {
        dataSource = TestDataSource()
    }

    @AfterEach
    fun tearDown() {
        dataSource.close()
        dataSource = TestDataSource()
    }

    @Test
    fun `oppretter, henter, oppdaterer og sletter varsler`() {
        val saksnummer = Fagsaknummer("123")

        dataSource.transaction { connection ->
            val sakRepo = KelvinSakRepositoryPostgres(connection)
            val varselRepo = VarselRepositoryPostgres(connection)

            opprettSak(sakRepo, saksnummer)

            val varsel = byggVarsel(
                saksnummer = saksnummer,
                varselId = VarselId(UUID.randomUUID()),
                typeVarsel = TypeVarsel.OPPGAVE,
                typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                sendingstidspunkt = Instant.now(),
                status = VarselStatus.PLANLAGT,
                forPeriode = Periode(LocalDate.of(2020, 12, 1), LocalDate.of(2020, 12, 22)),
                opprettet = Instant.now(),
                sistEndret = Instant.now()
            )

            varselRepo.upsert(varsel)

            val annenSak = Fagsaknummer("321")
            opprettSak(sakRepo, annenSak)
            val urelatertVarsel = byggVarsel(saksnummer = annenSak)
            varselRepo.upsert(urelatertVarsel)

            varselRepo.hentVarsler(saksnummer).also { varsler ->
                assertThat(varsler).containsExactly(varsel)
            }

            val oppdatertVarsel = Varsel(
                varselId = varsel.varselId,
                typeVarsel = TypeVarsel.BESKJED,
                typeVarselOm = TypeVarselOm.OPPLYSNINGSBEHOV,
                saksnummer = saksnummer,
                sendingstidspunkt = varsel.sendingstidspunkt.plus(3, ChronoUnit.DAYS),
                status = VarselStatus.SENDT,
                forPeriode = Periode(LocalDate.of(2021, 2, 3), LocalDate.of(2021, 3, 12)),
                opprettet = varsel.opprettet.plus(1, ChronoUnit.DAYS),
                sistEndret = varsel.sistEndret.plus(2, ChronoUnit.DAYS),
                sendtTidspunkt = varsel.sistEndret.plus(4, ChronoUnit.DAYS),
            )

            varselRepo.upsert(oppdatertVarsel)

            varselRepo.hentVarsler(saksnummer).also { varsler ->
                assertThat(varsler).containsExactly(oppdatertVarsel)
            }

            varselRepo.slettPlanlagtVarsel(varsel.varselId)
            varselRepo.hentVarsler(saksnummer).also { varsler ->
                assertThat(varsler).containsExactly(oppdatertVarsel) // kun planlagt varsel kan slettes
            }

            varselRepo.upsert(oppdatertVarsel.copy(status = VarselStatus.PLANLAGT))
            varselRepo.slettPlanlagtVarsel(varsel.varselId)
            varselRepo.hentVarsler(saksnummer).also { varsler ->
                assertThat(varsler).isEmpty()
            }

            varselRepo.hentVarsler(urelatertVarsel.saksnummer).also { varsler ->
                assertThat(varsler).containsExactly(urelatertVarsel)
            }
        }
    }

    @Test
    fun `markerer bare et planlagt varsel som sendt`() {
        val saksnummer = Fagsaknummer("123")

        dataSource.transaction { connection ->
            val varselRepo = VarselRepositoryPostgres(connection)
            opprettSak(KelvinSakRepositoryPostgres(connection), saksnummer)
            val varsel = byggVarsel(saksnummer = saksnummer)
            varselRepo.upsert(varsel)
            val sendtTidspunkt = varsel.sendingstidspunkt.plusSeconds(60)

            varselRepo.markerSomSendt(varsel.varselId, sendtTidspunkt)

            assertThrows<IllegalStateException> {
                varselRepo.markerSomSendt(varsel.varselId, sendtTidspunkt.plusSeconds(60))
            }
            assertThat(varselRepo.hentVarsler(saksnummer)).containsExactly(
                varsel.copy(
                    status = VarselStatus.SENDT,
                    sistEndret = sendtTidspunkt,
                    sendtTidspunkt = sendtTidspunkt
                )
            )
        }
    }

    @Test
    fun `tilbakefyller sendetidspunkt bare for sendte varsler`() {
        val saksnummer = Fagsaknummer("123")

        dataSource.transaction { connection ->
            val varselRepo = VarselRepositoryPostgres(connection)
            opprettSak(KelvinSakRepositoryPostgres(connection), saksnummer)
            val sendt = byggVarsel(saksnummer = saksnummer, status = VarselStatus.SENDT)
            val inaktivert = byggVarsel(saksnummer = saksnummer, status = VarselStatus.INAKTIVERT)
            val planlagt = byggVarsel(saksnummer = saksnummer)
            listOf(sendt, inaktivert, planlagt).forEach(varselRepo::upsert)

            connection.execute("alter table varsel drop column sendt_tidspunkt")
            val migrering = checkNotNull(javaClass.getResource("/flyway/V1.38__legg_til_sendt_tidspunkt.sql"))
            connection.execute(migrering.readText())

            assertThat(varselRepo.hentVarsler(saksnummer)).containsExactlyInAnyOrder(
                sendt.copy(sendtTidspunkt = sendt.sistEndret),
                inaktivert,
                planlagt
            )
        }
    }

    @Test
    fun `henter varsler som skal sendes`() {
        val saksnummer1 = Fagsaknummer("1")
        val saksnummer2 = Fagsaknummer("2")
        val saksnummer3 = Fagsaknummer("3")
        val saksnummer4 = Fagsaknummer("4")

        dataSource.transaction { connection ->
            val clock = Clock.systemDefaultZone()
            val sakRepo = KelvinSakRepositoryPostgres(connection)
            val varselRepo = VarselRepositoryPostgres(connection)

            opprettSak(sakRepo, saksnummer1)
            opprettSak(sakRepo, saksnummer2)
            opprettSak(sakRepo, saksnummer3)
            opprettSak(sakRepo, saksnummer4)

            val fortid = Instant.now(clock).minus(1, ChronoUnit.MINUTES)
            val fremtid = Instant.now(clock).plus(1, ChronoUnit.MINUTES)

            val tidligereVarsler = listOf(
                byggVarsel(
                    saksnummer = saksnummer1,
                    typeVarsel = TypeVarsel.BESKJED,
                    typeVarselOm = TypeVarselOm.VALGFRITT_OPPLYSNINGSBEHOV,
                    status = VarselStatus.SENDT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2020, 12, 1), LocalDate.of(2020, 12, 22))
                ),
                byggVarsel(
                    saksnummer = saksnummer2,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.OPPLYSNINGSBEHOV,
                    status = VarselStatus.SENDT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2020, 12, 1), LocalDate.of(2020, 12, 22))
                ),
                byggVarsel(
                    saksnummer = saksnummer3,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.INAKTIVERT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2020, 12, 1), LocalDate.of(2020, 12, 22))
                )
            )

            val varslerSomSkalSendes = listOf(
                byggVarsel(
                    saksnummer = saksnummer1,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2021, 1, 12), LocalDate.of(2021, 1, 25))
                ),
                byggVarsel(
                    saksnummer = saksnummer2,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2021, 1, 26), LocalDate.of(2021, 2, 8))
                ),
                byggVarsel(
                    saksnummer = saksnummer3,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2021, 2, 9), LocalDate.of(2021, 2, 22))
                ),
                byggVarsel(
                    saksnummer = saksnummer4,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.OPPLYSNINGSBEHOV,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fortid,
                    forPeriode = Periode(LocalDate.of(2021, 2, 23), LocalDate.of(2021, 3, 8))
                )
            )
            val fremtidigeVarsler = listOf(
                byggVarsel(
                    saksnummer = saksnummer2,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fremtid,
                    forPeriode = Periode(LocalDate.of(2021, 3, 9), LocalDate.of(2021, 3, 22))
                ),
                byggVarsel(
                    saksnummer = saksnummer3,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fremtid,
                    forPeriode = Periode(LocalDate.of(2021, 3, 23), LocalDate.of(2021, 4, 5))
                ),
                byggVarsel(
                    saksnummer = saksnummer4,
                    typeVarsel = TypeVarsel.OPPGAVE,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    sendingstidspunkt = fremtid,
                    forPeriode = Periode(LocalDate.of(2021, 4, 6), LocalDate.of(2021, 4, 19))
                )
            )

            val alleVarsler = tidligereVarsler + varslerSomSkalSendes + fremtidigeVarsler

            alleVarsler.forEach {
                varselRepo.upsert(it)
            }

            assertThat(
                varselRepo.hentVarsler(saksnummer1) +
                        varselRepo.hentVarsler(saksnummer2) +
                        varselRepo.hentVarsler(saksnummer3) +
                        varselRepo.hentVarsler(saksnummer4)
            ).containsExactlyInAnyOrder(
                *alleVarsler.toTypedArray()
            )

            varselRepo.hentVarslerForUtsending(clock).also {
                assertThat(it).containsExactlyInAnyOrder(*varslerSomSkalSendes.toTypedArray())
            }
        }
    }

    @Test
    fun `kan ikke ha to planlagte varsler for samme saksnummer, type og periode`() {
        val saksnummer = Fagsaknummer("765")
        val periode = Periode(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 14))

        dataSource.transaction { connection ->
            val sakRepo = KelvinSakRepositoryPostgres(connection)
            val varselRepo = VarselRepositoryPostgres(connection)

            opprettSak(sakRepo, saksnummer)

            varselRepo.upsert(
                byggVarsel(
                    saksnummer = saksnummer,
                    typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                    status = VarselStatus.PLANLAGT,
                    forPeriode = periode
                )
            )

            assertThrows<Exception> {
                varselRepo.upsert(
                    byggVarsel(
                        saksnummer = saksnummer,
                        typeVarselOm = TypeVarselOm.MELDEPLIKTPERIODE,
                        status = VarselStatus.PLANLAGT,
                        forPeriode = periode
                    )
                )
            }
        }
    }

    private fun opprettSak(sakRepo: KelvinSakRepository, saksnummer: Fagsaknummer) {
        sakRepo.upsertSak(
            saksnummer = saksnummer,
            sakenGjelderFor = Periode(LocalDate.of(2020, 12, 1), LocalDate.of(2020, 12, 22)),
            identer = listOf(Ident("1".repeat(11))),
            meldeperioder = listOf(),
            meldeplikt = listOf(),
            opplysningsbehov = listOf(),
            status = KelvinSakStatus.LØPENDE
        )
    }
}