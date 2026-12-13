-- KEYS[1] counter, KEYS[2] claims hash. ARGV[1] buyerId.
-- Buy now failed after the claim: a CLAIMED entry is dropped and its slot given back, so the buyer may claim
-- again. USED, RETURNED and no claim stay. Only that move adds the slot, so running it twice adds one. A
-- missing counter is left missing: its rebuild no longer counts the claim. Returns 1 if it changed.
local state = redis.call('HGET', KEYS[2], ARGV[1])
if not state or string.sub(state, 1, 2) ~= 'C:' then return 0 end
redis.call('HDEL', KEYS[2], ARGV[1])
if redis.call('EXISTS', KEYS[1]) == 1 then redis.call('INCR', KEYS[1]) end
return 1
