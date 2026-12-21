-- Deletes a recurring job and the record of its runs' slots; the runs' jobs stay.
-- KEYS[1]: its hash. ARGV: prefix, id. Returns 1 if it existed, else 0.
redis.call('ZREM', P .. 'recurring', ARGV[2])
redis.call('ZREM', P .. 'recurring-due', ARGV[2])
redis.call('DEL', P .. 'recurring-runs:' .. ARGV[2])
return redis.call('DEL', KEYS[1])
