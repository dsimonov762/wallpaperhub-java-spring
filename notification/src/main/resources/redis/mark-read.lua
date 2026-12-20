-- KEYS: the entry, the unread index. ARGV: the user, now in ms, the id. Returns 0 when the entry is not the user's, else 1.
local owner = redis.call('HGET', KEYS[1], 'userId')
if (not owner) or owner ~= ARGV[1] then
  return 0
end
if redis.call('HGET', KEYS[1], 'read') ~= '1' then
  redis.call('HSET', KEYS[1], 'read', '1', 'readAt', ARGV[2])
end
redis.call('ZREM', KEYS[2], ARGV[3])
return 1
