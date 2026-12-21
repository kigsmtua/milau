-- Reads one page of the recurring jobs, by id, with the total.
-- KEYS[1]: the recurring job set. ARGV: prefix, offset, limit. Returns { total, recurring jobs }.
local offset = tonumber(ARGV[2])
local total = redis.call('ZCARD', KEYS[1])
local items = {}
for n, id in ipairs(redis.call('ZRANGE', KEYS[1], offset, offset + tonumber(ARGV[3]) - 1)) do
    items[n] = read_recurring(id)
end
return { total, items }
