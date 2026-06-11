-- KEYS[1] = order:idempotent:{orderCode}
-- Returns: 1 = first time (set successfully), 0 = already processed
local exists = redis.call('EXISTS', KEYS[1])
if exists == 0 then
    redis.call('SET', KEYS[1], '1', 'EX', 86400)
    return 1
else
    return 0
end
