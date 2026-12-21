-- Writes jobs, each only if it is still at the version its writer read: the optimistic check.
-- ARGV: prefix, count, then count writes of 11 arguments each: id, expected version, state, version,
-- attempt, lease_owner, lease_expires_at, history, ready_at, lease score, updated_at.
-- Returns one outcome per write: 'ok', 'missing', or 'conflict:<stored version>'.
local count = tonumber(ARGV[2])
local outcomes = {}
for n = 0, count - 1 do
    local i = 3 + n * 11
    local id = ARGV[i]
    local key = job_key(id)
    local f = redis.call('HMGET', key, 'version', 'queue', 'state', 'staged')
    if not f[1] or f[4] == '1' then
        outcomes[n + 1] = 'missing'
    elseif f[1] ~= ARGV[i + 1] then
        outcomes[n + 1] = 'conflict:' .. f[1]
    else
        unindex(id, f[2], f[3])
        redis.call('HSET', key, 'state', ARGV[i + 2], 'version', ARGV[i + 3], 'attempt', ARGV[i + 4],
            'lease_owner', ARGV[i + 5], 'lease_expires_at', ARGV[i + 6], 'history', ARGV[i + 7],
            'ready_at', ARGV[i + 8], 'updated_at', ARGV[i + 10])
        index(id, f[2], ARGV[i + 2], ARGV[i + 8], ARGV[i + 9], ARGV[i + 10])
        outcomes[n + 1] = 'ok'
    end
end
return outcomes
