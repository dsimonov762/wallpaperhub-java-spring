-- KEYS: the entry, the inbox, the unread index, the live channel.
-- ARGV: id, score (creation time in ms), ttl in seconds, how many of the newest entries to keep, the live frame, then field/value pairs of the hash.
redis.call('HSET', KEYS[1], unpack(ARGV, 6))
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[3]))
redis.call('ZADD', KEYS[2], ARGV[2], ARGV[1])
redis.call('ZADD', KEYS[3], ARGV[2], ARGV[1])
local keep = tonumber(ARGV[4])
redis.call('ZREMRANGEBYRANK', KEYS[2], 0, -(keep + 1))
redis.call('ZREMRANGEBYRANK', KEYS[3], 0, -(keep + 1))
redis.call('PUBLISH', KEYS[4], ARGV[5])
return 1
