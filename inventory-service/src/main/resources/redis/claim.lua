-- KEYS[1] counter, KEYS[2] claims hash. ARGV[1] buyerId, ARGV[2] now (epoch millis).
-- Claims hash values: "C:<claimedAtMillis>" claimed, "U" used by an order, "R" returned.
-- Returns CLAIMED, SOLD_OUT, ALREADY_USED, or MISSING when the counter must be rebuilt first.
local state = redis.call('HGET', KEYS[2], ARGV[1])
if state then
  if state == 'R' then return 'ALREADY_USED' end
  return 'CLAIMED'
end
local left = redis.call('GET', KEYS[1])
if not left then return 'MISSING' end
if tonumber(left) <= 0 then return 'SOLD_OUT' end
redis.call('DECR', KEYS[1])
redis.call('HSET', KEYS[2], ARGV[1], 'C:' .. ARGV[2])
return 'CLAIMED'
