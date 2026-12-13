-- KEYS[1] counter, KEYS[2] claims hash. ARGV[1] buyerId.
-- The order's unit came back while the sale runs: USED becomes RETURNED and the slot is free again.
-- Only that move adds the slot, so running it twice adds one. A missing counter is left missing: its
-- rebuild reads the unit back from the database. Returns 1 if it changed.
if redis.call('HGET', KEYS[2], ARGV[1]) ~= 'U' then return 0 end
redis.call('HSET', KEYS[2], ARGV[1], 'R')
if redis.call('EXISTS', KEYS[1]) == 1 then redis.call('INCR', KEYS[1]) end
return 1
