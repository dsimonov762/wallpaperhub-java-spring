-- KEYS: queue:email:due, queue:email:processing. ARGV: now in ms, the end of the lease in ms, the most jobs to take.
-- First gives back the jobs whose lease ran out, then leases the due ones. Returns the ids joined by commas (an empty string for none).
local lost = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1])
for _, id in ipairs(lost) do
  redis.call('ZREM', KEYS[2], id)
  redis.call('ZADD', KEYS[1], ARGV[1], id)
end
local ids = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, tonumber(ARGV[3]))
for _, id in ipairs(ids) do
  redis.call('ZREM', KEYS[1], id)
  redis.call('ZADD', KEYS[2], ARGV[2], id)
end
return table.concat(ids, ',')
