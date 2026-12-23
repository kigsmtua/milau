-- Milau job storage, schema version 4: job logs and progress.
--
-- Applied by PostgresJobStorage on startup with search_path set to the configured schema.
-- Never edit an applied migration: its checksum is recorded and checked on every startup.
-- Change the schema by adding the next migration instead.

-- One row per job that logged or reported progress. It is kept apart from milau_jobs so that writing
-- it neither rewrites the job's row nor takes part in the job's versioning.
create table milau_job_output (
    job_id            uuid        primary key references milau_jobs (id) on delete cascade,
    -- The number of the last line ever added to the job's log. Updating it locks the row, so
    -- concurrent writers number their lines one after the other.
    last_log_sequence bigint      not null default 0,
    -- The progress last reported, by which run (claim) of the job and when; null until
    -- the job reports any.
    progress_run      integer,
    progress_done     bigint,
    progress_total    bigint,
    progress_at       timestamptz,

    constraint milau_job_output_progress_check
        check (num_nulls(progress_run, progress_done, progress_total, progress_at) in (0, 4)),
    constraint milau_job_output_done_check check (progress_done between 0 and progress_total)
);

-- The latest lines of each job's log, numbered from 1; older lines are deleted as new ones come.
create table milau_job_logs (
    job_id    uuid        not null references milau_jobs (id) on delete cascade,
    sequence  bigint      not null,
    attempt   integer     not null,
    logged_at timestamptz not null,
    level     text        not null,
    message   text        not null,

    primary key (job_id, sequence),
    constraint milau_job_logs_level_check check (level in ('DEBUG', 'INFO', 'WARN', 'ERROR'))
);
