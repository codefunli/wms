-- Scheduled jobs run on one backend only when several run (design doc 8.30)
create table scheduled_locks (
  name varchar(80) primary key,
  locked_until timestamptz not null,
  locked_at timestamptz not null,
  locked_by varchar(160) not null
);
