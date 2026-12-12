-- KEYS[1] lines hash, KEYS[2] version. ARGV[1] the cart version the order was placed from,
-- ARGV[2] now (epoch millis), ARGV[3..] product ids.
-- Removes a line only if it has not changed since that version. If any line was removed the version
-- moves on (never backwards); returns how many were removed.
local cartVersion = tonumber(ARGV[1])
local removed = 0
for i = 3, #ARGV do
  local line = redis.call('HGET', KEYS[1], ARGV[i])
  if line then
    local changedAt = tonumber(string.match(line, '^%d+:%d+:(%d+)$'))
    if changedAt and changedAt <= cartVersion then
      redis.call('HDEL', KEYS[1], ARGV[i])
      removed = removed + 1
    end
  end
end
if removed > 0 then
  if redis.call('EXISTS', KEYS[2]) == 0 then redis.call('SET', KEYS[2], ARGV[2]) end
  redis.call('INCR', KEYS[2])
end
return removed
