-- KEYS: the preferences hash. ARGV: the version the caller saw ("" for any), locale, email, inApp, digest (0 or 1), now in ms.
-- Returns the new version, or -1 when the version the caller saw is not the current one (0 while the hash does not exist).
local current = tonumber(redis.call('HGET', KEYS[1], 'version') or '0')
if ARGV[1] ~= '' and tonumber(ARGV[1]) ~= current then
  return -1
end
local nextVersion = current + 1
redis.call('HSET', KEYS[1], 'locale', ARGV[2], 'email', ARGV[3], 'inApp', ARGV[4], 'digest', ARGV[5],
  'version', tostring(nextVersion), 'updatedAt', ARGV[6])
return nextVersion
