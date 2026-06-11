-- KEYS[1] = order:lock:{orderCode}
-- ARGV[1] = lock token (must match the holder to release)
-- Returns: 1 = released, 0 = not the holder (no-op, prevents releasing someone else's lock)
if redis.call('GET', KEYS[1]) == ARGV[1] then
    return redis.call('DEL', KEYS[1])
else
    return 0
end
