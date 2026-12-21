-- Forgets every server whose last heartbeat is at or before cutoff.
-- ARGV: prefix, cutoff. Returns how many were forgotten.
local ids = redis.call('ZRANGE', P .. 'servers', '-inf', ARGV[2], 'BYSCORE')
for _, id in ipairs(ids) do
    redis.call('DEL', P .. 'server:' .. id)
    redis.call('ZREM', P .. 'servers', id)
end
return #ids
