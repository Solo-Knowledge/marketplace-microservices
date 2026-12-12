-- KEYS[1] lines hash, KEYS[2] version. ARGV[1] productId, ARGV[2] quantity, ARGV[3] now (epoch millis).
-- A lost version key restarts from the clock, so a version never goes backwards.
if redis.call('EXISTS', KEYS[2]) == 0 then redis.call('SET', KEYS[2], ARGV[3]) end
local version = redis.call('INCR', KEYS[2])
local addedAt = ARGV[3]
local existing = redis.call('HGET', KEYS[1], ARGV[1])
if existing then
  local kept = string.match(existing, '^%d+:(%d+):')
  if kept then addedAt = kept end
end
redis.call('HSET', KEYS[1], ARGV[1], ARGV[2] .. ':' .. addedAt .. ':' .. version)
return version
