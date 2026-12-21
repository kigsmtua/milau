-- Creates or updates a recurring job, only if it is still at the version the saver read: '' for a
-- recurring job the saver found missing.
-- KEYS[1]: its hash. ARGV: prefix, id, expected version, then the RECURRING_FIELDS values in order,
-- then the next run as a score. Returns 'ok' or 'conflict'.
local stored = redis.call('HGET', KEYS[1], 'version')
if ARGV[3] == '' then
    if stored then
        return 'conflict'
    end
elseif stored ~= ARGV[3] then
    return 'conflict'
end
local values = {}
for n, field in ipairs(RECURRING_FIELDS) do
    values[#values + 1] = field
    values[#values + 1] = ARGV[3 + n]
end
redis.call('HSET', KEYS[1], unpack(values))
redis.call('ZADD', P .. 'recurring', 0, ARGV[2])
redis.call('ZADD', P .. 'recurring-due', ARGV[4 + #RECURRING_FIELDS], ARGV[2])
return 'ok'
