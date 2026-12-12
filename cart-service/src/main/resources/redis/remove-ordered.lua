-- KEYS[1] lines hash. ARGV[1] the cart version the order was placed from, ARGV[2..] product ids.
-- Removes a line only if it has not changed since that version; returns how many were removed.
local cartVersion = tonumber(ARGV[1])
local removed = 0
for i = 2, #ARGV do
  local line = redis.call('HGET', KEYS[1], ARGV[i])
  if line then
    local changedAt = tonumber(string.match(line, '^%d+:%d+:(%d+)$'))
    if changedAt and changedAt <= cartVersion then
      redis.call('HDEL', KEYS[1], ARGV[i])
      removed = removed + 1
    end
  end
end
return removed
