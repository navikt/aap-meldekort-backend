package no.nav.aap.varsel

import no.nav.aap.Periode
import no.nav.aap.komponenter.dbconnect.DBConnection
import no.nav.aap.komponenter.dbconnect.Row
import no.nav.aap.komponenter.repository.RepositoryFactory
import no.nav.aap.sak.Fagsaknummer
import java.time.Clock
import java.time.Instant

class VarselRepositoryPostgres(private val connection: DBConnection) : VarselRepository {
    override fun hentVarsler(saksnummer: Fagsaknummer): List<Varsel> {
        return connection.queryList(
            """
            select *
            from varsel
            where saksnummer = ?
        """
        ) {
            setParams {
                setString(1, saksnummer.asString)
            }
            setRowMapper {
                mapTilVarsel(it)
            }
        }
    }

    override fun upsert(varsel: Varsel) {
        connection.execute(
            """
            insert into varsel (varsel_id, type_varsel, type_varsel_om, saksnummer, sendingstidspunkt, status, for_periode, opprettet, sist_endret, sendt_tidspunkt)
            values (?, ?, ?, ?, ?, ?, ?::daterange, ?, ?, ?)
            on conflict (varsel_id)
            do update set
                type_varsel = excluded.type_varsel, 
                type_varsel_om = excluded.type_varsel_om, 
                saksnummer = excluded.saksnummer, 
                sendingstidspunkt = excluded.sendingstidspunkt, 
                status = excluded.status, 
                for_periode = excluded.for_periode, 
                opprettet = excluded.opprettet, 
                sist_endret = excluded.sist_endret,
                sendt_tidspunkt = excluded.sendt_tidspunkt
        """
        ) {
            setParams {
                setUUID(1, varsel.varselId.id)
                setEnumName(2, varsel.typeVarsel)
                setEnumName(3, varsel.typeVarselOm)
                setString(4, varsel.saksnummer.asString)
                setInstant(5, varsel.sendingstidspunkt)
                setEnumName(6, varsel.status)
                setPeriode(7, no.nav.aap.komponenter.type.Periode(varsel.forPeriode.fom, varsel.forPeriode.tom))
                setInstant(8, varsel.opprettet)
                setInstant(9, varsel.sistEndret)
                setInstant(10, varsel.sendtTidspunkt)
            }
        }
    }

    override fun markerSomSendt(varselId: VarselId, sendtTidspunkt: Instant) {
        connection.execute(
            """
            update varsel
            set status = 'SENDT', sendt_tidspunkt = ?, sist_endret = ?
            where varsel_id = ? and status = 'PLANLAGT'
            """
        ) {
            setParams {
                setInstant(1, sendtTidspunkt)
                setInstant(2, sendtTidspunkt)
                setUUID(3, varselId.id)
            }
            setResultValidator {
                check(it == 1) { "Forventet å markere ett planlagt varsel som sendt, men oppdaterte $it rader" }
            }
        }
    }

    override fun slettPlanlagtVarsel(varselId: VarselId) {
        connection.execute(
            """
            delete from varsel
            where varsel_id = ? and status = 'PLANLAGT'
            """
        ) {
            setParams {
                setUUID(1, varselId.id)
            }
            setResultValidator {
                require(it in 0..1)
            }
        }
    }

    override fun hentVarslerForUtsending(clock: Clock): List<Varsel> {
        return connection.queryList(
            """
            select *
            from varsel
            where status = ? and sendingstidspunkt <= ?
            for update 
        """
        ) {
            setParams {
                setEnumName(1, VarselStatus.PLANLAGT)
                setInstant(2, Instant.now(clock))
            }
            setRowMapper {
                mapTilVarsel(it)
            }
        }
    }

    private fun mapTilVarsel(row: Row): Varsel {
        return Varsel(
            varselId = VarselId(row.getUUID("varsel_id")),
            typeVarsel = row.getEnum("type_varsel"),
            typeVarselOm = row.getEnum("type_varsel_om"),
            saksnummer = Fagsaknummer(row.getString("saksnummer")),
            sendingstidspunkt = row.getInstant("sendingstidspunkt"),
            status = row.getEnum("status"),
            forPeriode = row.getPeriode("for_periode").let { dbPeriode -> Periode(dbPeriode.fom, dbPeriode.tom) },
            opprettet = row.getInstant("opprettet"),
            sistEndret = row.getInstant("sist_endret"),
            sendtTidspunkt = row.getInstantOrNull("sendt_tidspunkt")
        )
    }

    companion object : RepositoryFactory<VarselRepositoryPostgres> {
        override fun konstruer(connection: DBConnection): VarselRepositoryPostgres {
            return VarselRepositoryPostgres(connection)
        }
    }
}
