alter table varsel
    add column sendt_tidspunkt timestamp(3);

update varsel
set sendt_tidspunkt = sist_endret
where status = 'SENDT'
  and sendt_tidspunkt is null;
