-- KEYS: queue:email:job:{id}, queue:email:processing, queue:email:due.
-- ARGV: the job as JSON (one attempt further), the due time in ms, the job id, the TTL of the job in seconds.
redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[4])
redis.call('ZREM', KEYS[2], ARGV[3])
redis.call('ZADD', KEYS[3], ARGV[2], ARGV[3])
return 1
