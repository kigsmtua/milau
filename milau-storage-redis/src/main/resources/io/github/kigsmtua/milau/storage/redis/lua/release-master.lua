-- Gives up the master lease if the caller holds it. KEYS[1]: the master hash. ARGV: prefix, server id.
if redis.call('HGET', KEYS[1], 'owner') == ARGV[2] then
    redis.call('DEL', KEYS[1])
end
return 0
