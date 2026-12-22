-- KEYS: queue:email:job:{id}, queue:email:processing, queue:email:dead.
-- ARGV: the entry for the dead-letter list (JSON), the job id, how many entries to keep, the TTL of the list in seconds.
redis.call('LPUSH', KEYS[3], ARGV[1])
redis.call('LTRIM', KEYS[3], 0, tonumber(ARGV[3]) - 1)
redis.call('EXPIRE', KEYS[3], ARGV[4])
redis.call('ZREM', KEYS[2], ARGV[2])
redis.call('DEL', KEYS[1])
return 1
