package dev.ftbqtranslate.core.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Remembers which game process started which llama-server ({@code servers/<game pid>.pid}), so a
 * server left behind by a crashed game is stopped by the next game. Several game instances may
 * each run their own server at the same time; only servers whose game is gone are touched, and
 * only after checking that the pid still belongs to a llama-server (pids are reused).
 */
public final class ServerRegistry {
    private final Path dir;
    private final long ownPid;

    public ServerRegistry(Path home) {
        this(home.resolve("servers"), ProcessHandle.current().pid());
    }

    ServerRegistry(Path dir, long ownPid) {
        this.dir = dir;
        this.ownPid = ownPid;
    }

    public void register(long serverPid) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(file(ownPid), Long.toString(serverPid), StandardCharsets.UTF_8);
    }

    public void unregister() {
        try {
            Files.deleteIfExists(file(ownPid));
        } catch (IOException ignored) {
            // cleaned up by the next game
        }
    }

    /** Stops servers whose game process is gone. Returns how many were stopped. */
    public int cleanupStale() {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int stopped = 0;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.pid")) {
            for (Path f : s) {
                String name = f.getFileName().toString();
                long gamePid;
                long serverPid;
                try {
                    gamePid = Long.parseLong(name.substring(0, name.length() - 4));
                    serverPid = Long.parseLong(Files.readString(f, StandardCharsets.UTF_8).strip());
                } catch (NumberFormatException | IOException e) {
                    Files.deleteIfExists(f);
                    continue;
                }
                if (gamePid != ownPid && ProcessHandle.of(gamePid).map(ProcessHandle::isAlive).orElse(false)) {
                    continue;
                }
                Optional<ProcessHandle> server = ProcessHandle.of(serverPid);
                if (server.isPresent() && server.get().isAlive() && isLlamaServer(server.get())) {
                    server.get().destroy();
                    stopped++;
                }
                Files.deleteIfExists(f);
            }
        } catch (IOException ignored) {
            // best effort
        }
        return stopped;
    }

    static boolean isLlamaServer(ProcessHandle h) {
        return h.info().command()
                .map(c -> Path.of(c).getFileName().toString().toLowerCase(Locale.ROOT))
                .map(n -> n.equals("llama-server") || n.equals("llama-server.exe"))
                .orElse(false);
    }

    private Path file(long gamePid) {
        return dir.resolve(gamePid + ".pid");
    }
}
