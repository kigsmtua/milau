-- Reads one page of the jobs in a state, by id, with the total.
-- KEYS[1]: the state's set. ARGV: prefix, offset, limit. Returns { total, jobs }.
local offset = tonumber(ARGV[2])
local total = redis.call('ZCARD', KEYS[1])
local ids = redis.call('ZRANGE', KEYS[1], offset, offset + tonumber(ARGV[3]) - 1)
return { total, read_jobs(ids) }
