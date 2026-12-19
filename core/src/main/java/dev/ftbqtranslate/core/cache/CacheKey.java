package dev.ftbqtranslate.core.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Cache keys: a hash of the settings fingerprint and the exact source line.
 *
 * <p>Keys depend only on the text, never on quest ids. A modpack update re-translates only the
 * lines that changed, and identical lines are shared across packs and Minecraft versions.
 */
public final class CacheKey {
    private CacheKey() {
    }

    /** 128-bit SHA-256 prefix, hex. */
    public static String of(String fingerprint, String sourceLine) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(fingerprint.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(sourceLine.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest(), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
