-- Stores the runs of a recurring job and moves its next run on, if it is still at the version the
-- scheduler read. A slot that already has a run gets no second one. Nothing is written unless all of
-- it can be.
-- KEYS[1]: the recurring job's hash. ARGV: prefix, id, expected version, new version, next run,
-- next run as a score, count, then count runs of 1 + NEW_JOB_ARGS each: the slot as a score, then
-- the run's job.
-- Returns { 'ok', indexes of the runs created, from 0, recurring job }, { 'missing' },
-- { 'conflict', stored version } or { 'exists', job id }.
local stored = redis.call('HGET', KEYS[1], 'version')
if not stored then
    return { 'missing' }
end
if stored ~= ARGV[3] then
    return { 'conflict', stored }
end
local runs = P .. 'recurring-runs:' .. ARGV[2]
local stride = 1 + NEW_JOB_ARGS
local fresh = {}
for n = 0, tonumber(ARGV[7]) - 1 do
    local i = 8 + n * stride
    if redis.call('HEXISTS', runs, ARGV[i]) == 0 then
        if redis.call('EXISTS', job_key(ARGV[i + 1])) == 1 then
            return { 'exists', ARGV[i + 1] }
        end
        fresh[#fresh + 1] = n
    end
end
for _, n in ipairs(fresh) do
    local i = 8 + n * stride
    local id = write_new_job(ARGV, i + 1, false, nil)
    redis.call('HSET', job_key(id), 'run_of', ARGV[2], 'run_slot', ARGV[i])
    redis.call('HSET', runs, ARGV[i], id)
end
redis.call('HSET', KEYS[1], 'next_run_at', ARGV[5], 'version', ARGV[4])
redis.call('ZADD', P .. 'recurring-due', ARGV[6], ARGV[2])
return { 'ok', fresh, read_recurring(ARGV[2]) }
