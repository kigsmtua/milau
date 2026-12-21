-- Milau job storage, schema version 2: background job servers.
--
-- Applied by PostgresJobStorage on startup with search_path set to the configured schema.
-- Never edit an applied migration: its checksum is recorded and checked on every startup.
-- Change the schema by adding the next migration instead.

-- One row per running background job server, refreshed by its heartbeat.
create table milau_servers (
    id                 text        primary key,
    name               text        not null,
    queues             text[]      not null,
    worker_count       integer     not null,
    first_heartbeat_at timestamptz not null,
    last_heartbeat_at  timestamptz not null,

    constraint milau_servers_worker_count_check check (worker_count > 0),
    constraint milau_servers_heartbeat_check check (last_heartbeat_at >= first_heartbeat_at)
);

-- The master lease: at most one row, held by the server that runs cluster-wide maintenance.
create table milau_master (
    singleton  boolean     primary key default true,
    owner      text        not null,
    expires_at timestamptz not null,

    constraint milau_master_singleton_check check (singleton)
);

-- Orphan recovery: PROCESSING jobs by lease expiry.
create index milau_jobs_lease_idx on milau_jobs (lease_expires_at, id) where lease_expires_at is not null;

-- Retention: finished jobs by the time they finished.
create index milau_jobs_retention_idx on milau_jobs (state, updated_at)
    where state in ('SUCCEEDED', 'FAILED', 'DELETED');
