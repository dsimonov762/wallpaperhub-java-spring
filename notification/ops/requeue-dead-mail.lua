-- Puts mails from the dead-letter list back into the queue, oldest first (a person runs this once the cause is fixed: see docs/CHEATSHEET.md).
-- KEYS: queue:email:dead, queue:email:due.
-- ARGV: the time now in ms, the most mails to move.
-- Every mail starts again: attempt 1, created now (so it gets its full time before the worker gives up). An entry that cannot be read
-- stays on the list. Returns how many mails were queued.
local dead, due = KEYS[1], KEYS[2]
local now, max = tonumber(ARGV[1]), tonumber(ARGV[2])
local ttl = 604800 -- 7 days, as the worker's own jobs
local moved, skipped = 0, {}
for _ = 1, math.min(max, redis.call('LLEN', dead)) do
  local raw = redis.call('RPOP', dead)
  if not raw then break end
  local ok, entry = pcall(cjson.decode, raw)
  local job = ok and type(entry) == 'table' and entry['job'] or nil
  if type(job) == 'table' and type(job['id']) == 'string' then
    job['attempt'] = 1
    job['createdAt'] = now
    redis.call('SET', 'queue:email:job:' .. job['id'], cjson.encode(job), 'EX', ttl)
    redis.call('ZADD', due, now, job['id'])
    moved = moved + 1
  else
    table.insert(skipped, raw)
  end
end
for _, raw in ipairs(skipped) do
  redis.call('RPUSH', dead, raw)
end
return moved
