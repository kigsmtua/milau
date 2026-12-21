-- Publishes staged jobs, all at once: indexes them, so claims and queries see them.
-- ARGV: prefix, then the ids. Returns { 'ok' }, or { 'missing', id } and publishes nothing if a
-- staged job expired before it was published.
for i = 2, #ARGV do
    if redis.call('HGET', job_key(ARGV[i]), 'staged') ~= '1' then
        return { 'missing', ARGV[i] }
    end
end
for i = 2, #ARGV do
    local key = job_key(ARGV[i])
    local f = redis.call('HMGET', key, 'queue', 'state', 'ready_at', 'updated_at')
    redis.call('HDEL', key, 'staged')
    redis.call('PERSIST', key)
    index(ARGV[i], f[1], f[2], f[3], '', f[4])
end
return { 'ok' }
