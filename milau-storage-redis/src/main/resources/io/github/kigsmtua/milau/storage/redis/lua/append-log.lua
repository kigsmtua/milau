-- Adds lines to the end of a job's log and drops the oldest ones over the limit. The job's
-- log_sequence counts every line ever added, so the last line of the list has that number.
-- KEYS[1]: the job's log list. ARGV: prefix, id, the most lines kept, then the lines as JSON.
-- Returns 1, or 0 if there is no such job.
local key = job_key(ARGV[2])
local f = redis.call('HMGET', key, 'version', 'staged')
if not f[1] or f[2] == '1' then
    return 0
end
for i = 4, #ARGV do
    redis.call('RPUSH', KEYS[1], ARGV[i])
end
redis.call('LTRIM', KEYS[1], -tonumber(ARGV[3]), -1)
redis.call('HINCRBY', key, 'log_sequence', #ARGV - 3)
return 1
