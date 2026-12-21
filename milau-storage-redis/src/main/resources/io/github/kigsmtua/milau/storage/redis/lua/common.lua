-- Shared by every Milau script: RedisJobStorage puts this file in front of each script's body.
--
-- ARGV[1] is always the key prefix, such as '{milau}:'. Every key starts with it, so every key of one
-- storage is in the same hash slot. Times are epoch microseconds, passed in from Java as strings and
-- used only as sorted-set scores and in comparisons: a script never turns a time into a string itself.

local P = ARGV[1]

-- A job in one of these states is never claimed again, and can be purged.
local TERMINAL = { SUCCEEDED = true, FAILED = true, DELETED = true }

-- The fields a job is read from, in the order RedisJobStorage decodes them, after the id.
local JOB_FIELDS = { 'type', 'queue', 'name', 'args', 'labels', 'metadata', 'max_retries', 'created_at',
    'version', 'attempt', 'lease_owner', 'lease_expires_at', 'history', 'staged' }

-- How many arguments describe one new job; see write_new_job.
local NEW_JOB_ARGS = 13

-- The fields a recurring job is read from, in the order RedisJobStorage decodes them, after the id.
local RECURRING_FIELDS = { 'schedule', 'zone', 'type', 'queue', 'name', 'args', 'labels', 'metadata',
    'max_retries', 'missed_run_policy', 'next_run_at', 'created_at', 'updated_at', 'version' }

local function job_key(id)
    return P .. 'job:' .. id
end

-- Returns { id, JOB_FIELDS... }; a missing field is false, which reaches Java as null.
local function read_job(id)
    local fields = redis.call('HMGET', job_key(id), unpack(JOB_FIELDS))
    table.insert(fields, 1, id)
    return fields
end

local function read_jobs(ids)
    local jobs = {}
    for n, id in ipairs(ids) do
        jobs[n] = read_job(id)
    end
    return jobs
end

-- Returns { id, RECURRING_FIELDS... }.
local function read_recurring(id)
    local fields = redis.call('HMGET', P .. 'recurring-job:' .. id, unpack(RECURRING_FIELDS))
    table.insert(fields, 1, id)
    return fields
end

-- Takes a job out of the indexes its state put it in.
local function unindex(id, queue, state)
    redis.call('ZREM', P .. 'state:' .. state, id)
    redis.call('ZREM', P .. 'ready:' .. queue, id)
    redis.call('ZREM', P .. 'leases', id)
    if TERMINAL[state] then
        redis.call('ZREM', P .. 'ended:' .. state, id)
    end
end

-- Puts a job in the indexes of its state:
--   state:<STATE>  every job in the state, all scored 0, so they sort by id: creation order
--   ready:<queue>  jobs that can be claimed, scored by when: enqueue time, due time or lease expiry
--   leases         PROCESSING jobs, scored by lease expiry
--   ended:<STATE>  SUCCEEDED, FAILED and DELETED jobs, scored by when they got there, for purging
-- ready and lease are '' when the job has none.
local function index(id, queue, state, ready, lease, updated)
    redis.call('ZADD', P .. 'state:' .. state, 0, id)
    if ready ~= '' then
        redis.call('ZADD', P .. 'ready:' .. queue, ready, id)
    end
    if lease ~= '' then
        redis.call('ZADD', P .. 'leases', lease, id)
    end
    if TERMINAL[state] then
        redis.call('ZADD', P .. 'ended:' .. state, updated, id)
    end
end

-- Stores the new job described by a[i] .. a[i + NEW_JOB_ARGS - 1]: id, type, queue, name, args,
-- labels, metadata, max_retries, created_at, state, history, ready_at, updated_at. A staged job is
-- stored but not indexed, and expires after ttl milliseconds unless it is published.
local function write_new_job(a, i, staged, ttl)
    local id = a[i]
    local key = job_key(id)
    redis.call('HSET', key,
        'type', a[i + 1], 'queue', a[i + 2], 'name', a[i + 3], 'args', a[i + 4], 'labels', a[i + 5],
        'metadata', a[i + 6], 'max_retries', a[i + 7], 'created_at', a[i + 8], 'state', a[i + 9],
        'version', '1', 'attempt', '0', 'lease_owner', '', 'lease_expires_at', '', 'history', a[i + 10],
        'ready_at', a[i + 11], 'updated_at', a[i + 12])
    if staged then
        redis.call('HSET', key, 'staged', '1')
        redis.call('PEXPIRE', key, ttl)
    else
        index(id, a[i + 2], a[i + 9], a[i + 11], '', a[i + 12])
    end
    return id
end
