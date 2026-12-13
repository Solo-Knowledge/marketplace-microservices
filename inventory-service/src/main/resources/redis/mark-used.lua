-- KEYS[1] claims hash. ARGV[1] buyerId.
-- The order for this claim reserved its unit: CLAIMED becomes USED. No claim at all (Redis lost it)
-- is recorded as USED too; RETURNED stays. The counter does not move. Returns 1 if it changed.
local state = redis.call('HGET', KEYS[1], ARGV[1])
if state == 'U' or state == 'R' then return 0 end
redis.call('HSET', KEYS[1], ARGV[1], 'U')
return 1
