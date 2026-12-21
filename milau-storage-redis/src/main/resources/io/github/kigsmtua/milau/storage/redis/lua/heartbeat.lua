-- Stores a server, or refreshes what it announced and its last heartbeat.
-- KEYS[1]: the server's hash. ARGV: prefix, id, name, queues, worker count, now.
-- Returns { first heartbeat, last heartbeat }.
local first = redis.call('HGET', KEYS[1], 'first_heartbeat_at')
if not first then
    first = ARGV[6]
end
local last = ARGV[6]
if tonumber(last) < tonumber(first) then
    last = first
end
redis.call('HSET', KEYS[1], 'name', ARGV[3], 'queues', ARGV[4], 'worker_count', ARGV[5],
    'first_heartbeat_at', first, 'last_heartbeat_at', last)
redis.call('ZADD', P .. 'servers', last, ARGV[2])
return { first, last }
