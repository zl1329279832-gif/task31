-- KEYS[1] = stock:available:{productId}
-- ARGV[1] = quantity to restore (add back to available after confirmed)
-- This is the reverse of confirm: stock was already permanently deducted,
-- now we add it back to available (e.g., for partial refund of confirmed items).
redis.call('INCRBY', KEYS[1], ARGV[1])
return 1
