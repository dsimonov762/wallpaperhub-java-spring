-- KEYS: conn:{user}. ARGV: now in ms, the end of the lease in ms, the connection id, the limit, the TTL of the key in seconds.
-- Returns 1 when the connection got a place, 0 when the user has the limit already.
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', ARGV[1])
if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[4]) then
  return 0
end
redis.call('ZADD', KEYS[1], ARGV[2], ARGV[3])
redis.call('EXPIRE', KEYS[1], ARGV[5])
return 1
