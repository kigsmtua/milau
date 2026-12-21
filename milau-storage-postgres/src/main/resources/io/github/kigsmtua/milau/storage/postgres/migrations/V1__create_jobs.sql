-- Milau job storage, schema version 1.
--
-- Applied by PostgresJobStorage on startup with search_path set to the configured schema.
-- Never edit an applied migration: its checksum is recorded and checked on every startup.
-- Change the schema by adding the next migration instead.

create table milau_jobs (
    -- The portable job descriptor (docs/job-descriptor.md).
    id               uuid        primary key,
    type             text        not null,
    queue            text        not null,
    name             text        not null,
    -- Kept as text, not json, so the arguments read back exactly as they were written.
    args             text        not null,
    labels           text[]      not null,
    -- json rather than jsonb: jsonb refuses the \u0000 escape, which a job's strings may hold.
    metadata         json        not null,
    max_retries      integer     not null,
    created_at       timestamptz not null,

    -- Storage bookkeeping.
    state            text        not null,
    version          bigint      not null,
    attempt          integer     not null,
    -- When the job becomes claimable: the enqueue time, the due time, or the lease expiry.
    -- Null in SUCCEEDED, FAILED and DELETED, which are never claimed.
    ready_at         timestamptz,
    lease_owner      text,
    lease_expires_at timestamptz,
    updated_at       timestamptz not null,
    -- Every state change, oldest first.
    history          json        not null,

    constraint milau_jobs_state_check
        check (state in ('SCHEDULED', 'ENQUEUED', 'PROCESSING', 'SUCCEEDED', 'FAILED', 'DELETED')),
    constraint milau_jobs_version_check check (version > 0),
    constraint milau_jobs_attempt_check check (attempt >= 0),
    constraint milau_jobs_lease_check
        check ((state = 'PROCESSING') = (lease_owner is not null)
            and (lease_owner is null) = (lease_expires_at is null)),
    constraint milau_jobs_ready_check
        check ((ready_at is null) = (state in ('SUCCEEDED', 'FAILED', 'DELETED')))
);

-- Claims: the claimable jobs of one queue, earliest ready first, ties broken by id.
create index milau_jobs_claim_idx on milau_jobs (queue, ready_at, id) where ready_at is not null;

-- Queries by state, oldest first.
create index milau_jobs_state_idx on milau_jobs (state, id);
