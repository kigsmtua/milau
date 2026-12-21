-- Reads recurring jobs whose next run is at or before dueBy, earliest first, ties broken by id.
-- KEYS[1]: the due set. ARGV: prefix, dueBy, offset, limit.
local items = {}
local ids = redis.call('ZRANGE', KEYS[1], '-inf', ARGV[2], 'BYSCORE', 'LIMIT', tonumber(ARGV[3]),
    tonumber(ARGV[4]))
for n, id in ipairs(ids) do
    items[n] = read_recurring(id)
end
return items
