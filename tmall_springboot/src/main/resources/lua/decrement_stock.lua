-- KEYS[1] = stock:available:{productId}
-- ARGV[1] = requested quantity
-- Returns: 1 = success, 0 = insufficient stock, -1 = key not found
local current = tonumber(redis.call('GET', KEYS[1]))
if current == nil then
    return -1
end
local requested = tonumber(ARGV[1])
if current >= requested then
    redis.call('DECRBY', KEYS[1], requested)
    local pid = string.sub(KEYS[1], 18)
    redis.call('INCRBY', 'stock:lock:' .. pid, requested)
    return 1
else
    return 0
end
