-- The first half of a claim: takes up to limit jobs that are ready by now from a queue, earliest first,
-- ties broken by id, and moves each one's ready time to the end of the claim's lease, so no other
-- claim sees it until then. The claimer then writes each job as PROCESSING with write.lua. If the
-- claimer dies first, the job is ready again when that lease would have expired.
-- KEYS[1]: the queue's ready set. ARGV: prefix, now, limit, reserved until.
-- Returns the jobs as they are stored.
local ids = redis.call('ZRANGE', KEYS[1], '-inf', ARGV[2], 'BYSCORE', 'LIMIT', 0, tonumber(ARGV[3]))
for _, id in ipairs(ids) do
    redis.call('ZADD', KEYS[1], 'XX', ARGV[4], id)
end
return read_jobs(ids)
