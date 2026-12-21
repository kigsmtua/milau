-- Reads PROCESSING jobs whose lease expired by now, earliest expiry first, ties broken by id.
-- KEYS[1]: the lease set. ARGV: prefix, now, limit.
local ids = redis.call('ZRANGE', KEYS[1], '-inf', ARGV[2], 'BYSCORE', 'LIMIT', 0, tonumber(ARGV[3]))
return read_jobs(ids)
