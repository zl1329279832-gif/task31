-- KEYS[1] = order:lock:{orderCode}
-- ARGV[1] = lock token (unique per holder)
-- ARGV[2] = ttl in milliseconds
-- Returns: 1 = acquired, 0 = already held by another holder
local ok = redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2])
if ok then
    return 1
else
    return 0
end
