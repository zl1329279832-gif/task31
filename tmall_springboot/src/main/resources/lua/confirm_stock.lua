-- KEYS[1] = stock:lock:{productId}
-- ARGV[1] = quantity to confirm
-- Converts reserved stock to permanent deduction (lock count decreases)
-- Returns: 1 = success, 0 = insufficient lock
local locked = tonumber(redis.call('GET', KEYS[1]))
if locked ~= nil and locked >= tonumber(ARGV[1]) then
    redis.call('DECRBY', KEYS[1], ARGV[1])
    return 1
else
    return 0
end
