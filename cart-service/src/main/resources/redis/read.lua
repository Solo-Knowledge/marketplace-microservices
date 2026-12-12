-- KEYS[1] lines hash, KEYS[2] version. Returns {version, field1, value1, ...} in one call, so the
-- version and the lines always belong together.
local result = { redis.call('GET', KEYS[2]) or '0' }
local all = redis.call('HGETALL', KEYS[1])
for i = 1, #all do result[#result + 1] = all[i] end
return result
