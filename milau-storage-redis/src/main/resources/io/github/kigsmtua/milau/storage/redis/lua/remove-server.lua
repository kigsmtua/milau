-- Forgets a server. KEYS[1]: its hash. ARGV: prefix, id. Returns 1 if it was known, else 0.
redis.call('ZREM', P .. 'servers', ARGV[2])
return redis.call('DEL', KEYS[1])
