package dev.questquill.core.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * The player's agreement to download the model (and accept its license). Stored next to the
 * downloads, in the game instance: asked once per instance, since each downloads its own copy.
 */
public final class Consent {
    private static final String FILE = "download-consent.txt";

    private Consent() {
    }

    public static boolean isGiven(Path home) {
        return Files.isRegularFile(home.resolve(FILE));
    }

    public static void give(Path home) throws IOException {
        Files.createDirectories(home);
        Files.writeString(home.resolve(FILE),
                "Downloads of llama.cpp and PLaMo 3 Translate (" + ModelCatalog.LICENSE_NAME + ", "
                        + ModelCatalog.LICENSE_URL + ") accepted in game at " + Instant.now() + "\n",
                StandardCharsets.UTF_8);
    }
}
