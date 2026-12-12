-- KEYS[1] lines hash, KEYS[2] version. ARGV[1] productId, ARGV[2] now (epoch millis).
-- Returns the version after the removal; a line that is not there changes nothing.
if redis.call('HDEL', KEYS[1], ARGV[1]) == 0 then
  return tonumber(redis.call('GET', KEYS[2]) or '0')
end
if redis.call('EXISTS', KEYS[2]) == 0 then redis.call('SET', KEYS[2], ARGV[2]) end
return redis.call('INCR', KEYS[2])
