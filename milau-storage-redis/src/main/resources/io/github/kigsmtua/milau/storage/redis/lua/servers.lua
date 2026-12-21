-- Reads every server. ARGV: prefix. Returns { id, name, queues, worker count, first, last } each.
local servers = {}
for n, id in ipairs(redis.call('ZRANGE', P .. 'servers', 0, -1)) do
    local fields = redis.call('HMGET', P .. 'server:' .. id, 'name', 'queues', 'worker_count',
        'first_heartbeat_at', 'last_heartbeat_at')
    table.insert(fields, 1, id)
    servers[n] = fields
end
return servers
