package dev.wallpaperhub.platform.id;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.time.Instant;

/** A ULID: 48 bits of time (milliseconds) and 80 random bits, as 26 characters of Crockford's base 32; ids sort by their creation time. */
public final class Ulid {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ulid() {}

    public static String next(Instant now) {
        byte[] bytes = new byte[16];
        long millis = now.toEpochMilli();
        for (int i = 5; i >= 0; i--) {
            bytes[i] = (byte) millis;
            millis >>>= 8;
        }
        byte[] random = new byte[10];
        RANDOM.nextBytes(random);
        System.arraycopy(random, 0, bytes, 6, 10);

        BigInteger value = new BigInteger(1, bytes);
        char[] out = new char[26];
        for (int i = 25; i >= 0; i--) {
            out[i] = ALPHABET[value.and(BigInteger.valueOf(31)).intValue()];
            value = value.shiftRight(5);
        }
        return new String(out);
    }
}
