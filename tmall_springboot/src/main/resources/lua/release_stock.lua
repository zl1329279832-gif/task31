-- KEYS[1] = stock:available:{productId}
-- ARGV[1] = quantity to release
-- Returns: 1 = released, 0 = already confirmed (lock insufficient, skip release)
local pid = string.sub(KEYS[1], 18)
local lockKey = 'stock:lock:' .. pid
local locked = tonumber(redis.call('GET', lockKey))
if locked == nil or locked < tonumber(ARGV[1]) then
    return 0
end
redis.call('INCRBY', KEYS[1], ARGV[1])
redis.call('DECRBY', lockKey, ARGV[1])
return 1
