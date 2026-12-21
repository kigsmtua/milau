-- Takes or renews the master lease: only when there is no master, the caller is the master, or the
-- master's lease expired by now. KEYS[1]: the master hash. ARGV: prefix, server id, now, expires at.
-- Returns 1 if the caller holds the lease, else 0.
local f = redis.call('HMGET', KEYS[1], 'owner', 'expires_at')
if f[1] and f[1] ~= ARGV[2] and tonumber(f[2]) > tonumber(ARGV[3]) then
    return 0
end
redis.call('HSET', KEYS[1], 'owner', ARGV[2], 'expires_at', ARGV[4])
return 1
