-- Removes for good up to limit jobs that entered a final state by cutoff, oldest first, their logs and
-- the record of the recurring job slot a removed job was the run of.
-- KEYS[1]: the state's ended set. ARGV: prefix, cutoff, limit. Returns how many were removed.
local ids = redis.call('ZRANGE', KEYS[1], '-inf', ARGV[2], 'BYSCORE', 'LIMIT', 0, tonumber(ARGV[3]))
for _, id in ipairs(ids) do
    local key = job_key(id)
    local f = redis.call('HMGET', key, 'queue', 'state', 'run_of', 'run_slot')
    if f[1] and f[2] then
        unindex(id, f[1], f[2])
    else
        redis.call('ZREM', KEYS[1], id)
    end
    redis.call('DEL', key, P .. 'job-log:' .. id)
    if f[3] and f[3] ~= '' then
        local runs = P .. 'recurring-runs:' .. f[3]
        if redis.call('HGET', runs, f[4]) == id then
            redis.call('HDEL', runs, f[4])
        end
    end
end
return #ids
