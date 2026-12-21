package dev.wallpaperhub.notification.stream;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;

/** {@code stream-ticket:{ticket}} = the user id, {@code SET ... EX} when issued and {@code GETDEL} when redeemed. */
public class RedisTicketStore implements TicketStore {

    private static final String PREFIX = "stream-ticket:";

    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();

    public RedisTicketStore(StringRedisTemplate redis, Duration ttl) {
        this.redis = redis;
        this.ttl = ttl;
    }

    @Override
    public String issue(String userId) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String ticket = HexFormat.of().formatHex(bytes);
        redis.opsForValue().set(PREFIX + ticket, userId, ttl);
        return ticket;
    }

    @Override
    public Optional<String> redeem(String ticket) {
        if (ticket == null || ticket.isBlank() || ticket.length() > 128) {
            return Optional.empty();
        }
        return Optional.ofNullable(redis.opsForValue().getAndDelete(PREFIX + ticket));
    }
}
