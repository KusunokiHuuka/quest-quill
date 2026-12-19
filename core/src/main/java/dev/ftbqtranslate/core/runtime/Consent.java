package dev.ftbqtranslate.core.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * The player's agreement to download the model (and accept its license). Stored in the shared
 * folder, so it is asked once per computer, not once per game instance.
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
