-- Removes staged jobs that will not be published. A job that is not staged is left alone.
-- ARGV: prefix, then the ids. Returns how many were removed.
local removed = 0
for i = 2, #ARGV do
    local key = job_key(ARGV[i])
    if redis.call('HGET', key, 'staged') == '1' then
        removed = removed + redis.call('DEL', key)
    end
end
return removed
