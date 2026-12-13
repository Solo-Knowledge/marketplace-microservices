-- KEYS[1] the bucket, a hash {tokens, at}. ARGV[1] tokens added per second, ARGV[2] burst (the most it
-- holds), ARGV[3] now (epoch millis). Takes one token if there is one.
-- Returns {allowed (1 or 0), retryAfterMillis (0 when allowed)}.
local perSecond = tonumber(ARGV[1])
local burst = tonumber(ARGV[2])
local now = tonumber(ARGV[3])
local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'at')
local tokens = tonumber(bucket[1])
local at = tonumber(bucket[2])
if tokens == nil or at == nil then
  tokens = burst
  at = now
end
-- Another gateway's clock may be behind: never move the bucket back in time.
if now > at then
  tokens = math.min(burst, tokens + (now - at) * perSecond / 1000)
  at = now
end
local allowed = 0
local retryAfter = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
else
  retryAfter = math.ceil((1 - tokens) * 1000 / perSecond)
end
redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'at', tostring(at))
-- Long enough to fill up again; after that a missing bucket is the same as a full one.
redis.call('PEXPIRE', KEYS[1], math.ceil(burst / perSecond * 1000) + 1000)
return {allowed, retryAfter}
