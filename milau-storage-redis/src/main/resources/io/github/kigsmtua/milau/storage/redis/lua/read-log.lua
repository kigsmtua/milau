-- Reads a job's log lines numbered higher than a given one, oldest first.
-- KEYS[1]: the job's log list. ARGV: prefix, id, after, limit.
-- Returns { the number of the first line returned, lines... }.
local last = tonumber(redis.call('HGET', job_key(ARGV[2]), 'log_sequence') or '0')
local first = last - redis.call('LLEN', KEYS[1]) + 1
local from = math.max(first, tonumber(ARGV[3]) + 1)
if from > last then
    return { 0 }
end
local lines = redis.call('LRANGE', KEYS[1], from - first, from - first + tonumber(ARGV[4]) - 1)
table.insert(lines, 1, from)
return lines
