-- KEYS[1] counter, KEYS[2] claims hash. ARGV[1] cutoff (epoch millis).
-- Claims made before the cutoff that no order used become RETURNED, each giving its slot back.
-- A missing counter is left missing: its rebuild no longer counts them. Returns how many came back.
local entries = redis.call('HGETALL', KEYS[2])
local cutoff = tonumber(ARGV[1])
local returned = 0
for i = 1, #entries, 2 do
  local value = entries[i + 1]
  if string.sub(value, 1, 2) == 'C:' and tonumber(string.sub(value, 3)) < cutoff then
    redis.call('HSET', KEYS[2], entries[i], 'R')
    returned = returned + 1
  end
end
if returned > 0 and redis.call('EXISTS', KEYS[1]) == 1 then redis.call('INCRBY', KEYS[1], returned) end
return returned
