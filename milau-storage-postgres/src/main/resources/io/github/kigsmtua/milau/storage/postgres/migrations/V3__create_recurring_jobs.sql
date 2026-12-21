-- Milau job storage, schema version 3: recurring jobs.
--
-- Applied by PostgresJobStorage on startup with search_path set to the configured schema.
-- Never edit an applied migration: its checksum is recorded and checked on every startup.
-- Change the schema by adding the next migration instead.

-- One row per recurring job: its definition and the scheduler's bookkeeping.
create table milau_recurring_jobs (
    id                text        primary key,
    -- A cron expression, or an ISO-8601 duration for an interval schedule.
    schedule          text        not null,
    -- The cron expression's time zone; null for an interval schedule.
    zone              text,
    -- The template every run's job descriptor is made from.
    type              text        not null,
    queue             text        not null,
    name              text        not null,
    args              text        not null,
    labels            text[]      not null,
    metadata          json        not null,
    max_retries       integer     not null,
    missed_run_policy text        not null,

    -- The next slot the scheduler has not yet made a run for.
    next_run_at       timestamptz not null,
    created_at        timestamptz not null,
    updated_at        timestamptz not null,
    version           bigint      not null,

    constraint milau_recurring_jobs_policy_check check (missed_run_policy in ('RUN_ONCE', 'SKIP')),
    constraint milau_recurring_jobs_version_check check (version > 0)
);

-- The scheduler's query: recurring jobs by next run.
create index milau_recurring_jobs_due_idx on milau_recurring_jobs (next_run_at, id);

-- The run made for each slot of a recurring job. The primary key keeps one run per slot, however
-- many schedulers race for it. A row goes when its recurring job is deleted or its job is purged.
create table milau_recurring_runs (
    recurring_job_id text        not null references milau_recurring_jobs (id) on delete cascade,
    slot             timestamptz not null,
    -- Deferred, so a run's row can claim the slot before its job is inserted, in one transaction.
    job_id           uuid        not null references milau_jobs (id) on delete cascade
        deferrable initially deferred,

    primary key (recurring_job_id, slot)
);

-- Purging a job deletes its run's row through the foreign key.
create index milau_recurring_runs_job_idx on milau_recurring_runs (job_id);
