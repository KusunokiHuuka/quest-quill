package dev.ftbqtranslate.core.runtime;

import java.net.URI;
import java.util.Locale;
import java.util.Objects;

/**
 * A pinned download: where it comes from, its SHA-256 and size. Nothing is used unless its hash
 * matches.
 */
public record Artifact(String fileName, URI url, String sha256, long size) {

    public Artifact {
        Objects.requireNonNull(fileName);
        Objects.requireNonNull(url);
        sha256 = sha256.toLowerCase(Locale.ROOT);
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("bad sha256 for " + fileName);
        }
        if (size <= 0) {
            throw new IllegalArgumentException("bad size for " + fileName);
        }
    }
}
