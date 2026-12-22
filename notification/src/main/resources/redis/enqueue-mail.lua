-- KEYS: queue:email:seen:{id}, queue:email:job:{id}, queue:email:due.
-- ARGV: the job as JSON, the due time in ms, the job id, the TTL of the marker and of the job in seconds.
-- Returns 1 when the job was added, 0 when a job of this id was queued before (the marker outlives the job, so a mail that is sent already is not made again).
local first = redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[4])
if not first then
  return 0
end
redis.call('SET', KEYS[2], ARGV[1], 'EX', ARGV[4])
redis.call('ZADD', KEYS[3], ARGV[2], ARGV[3])
return 1
