-- Creates new jobs: all of them, or none if one id is taken, a staged job's included.
-- ARGV: prefix, mode ('live' or 'staged'), staged ttl in ms, count, then count jobs of NEW_JOB_ARGS each.
-- A live job is indexed at once. A staged job is invisible until publish.lua indexes it.
-- Returns { 'ok' } or { 'exists', id }.
local staged = ARGV[2] == 'staged'
local count = tonumber(ARGV[4])
for n = 0, count - 1 do
    local id = ARGV[5 + n * NEW_JOB_ARGS]
    if redis.call('EXISTS', job_key(id)) == 1 then
        return { 'exists', id }
    end
end
for n = 0, count - 1 do
    write_new_job(ARGV, 5 + n * NEW_JOB_ARGS, staged, ARGV[3])
end
return { 'ok' }
