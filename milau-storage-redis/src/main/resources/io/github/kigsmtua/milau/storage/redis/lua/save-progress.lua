-- Stores a job's progress in its hash, unless a later attempt has reported some.
-- KEYS[1]: the job's hash. ARGV: prefix, attempt, done, total, at in epoch microseconds.
-- Returns 1, or 0 if there is no such job.
local f = redis.call('HMGET', KEYS[1], 'version', 'staged', 'progress_attempt')
if not f[1] or f[2] == '1' then
    return 0
end
if not f[3] or tonumber(f[3]) <= tonumber(ARGV[2]) then
    redis.call('HSET', KEYS[1], 'progress_attempt', ARGV[2], 'progress_done', ARGV[3],
        'progress_total', ARGV[4], 'progress_at', ARGV[5])
end
return 1
