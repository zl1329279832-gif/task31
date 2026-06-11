-- KEYS[1] = stock:available:{productId}
-- ARGV[1] = quantity to release
-- Returns: 1 = success
local pid = string.sub(KEYS[1], 18)
redis.call('INCRBY', KEYS[1], ARGV[1])
redis.call('DECRBY', 'stock:lock:' .. pid, ARGV[1])
return 1
