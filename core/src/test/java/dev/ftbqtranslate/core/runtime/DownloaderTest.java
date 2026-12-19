package dev.ftbqtranslate.core.runtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DownloaderTest {
    @TempDir
    Path dir;
    TestHttp http;
    Downloader dl;
    byte[] data;

    @BeforeEach
    void setUp() throws IOException {
        http = new TestHttp();
        dl = new Downloader(Downloader.defaultClient(), Duration.ofSeconds(10));
        data = new byte[3_000_000];
        new Random(1).nextBytes(data);
    }

    @AfterEach
    void tearDown() {
        http.close();
    }

    @Test
    void downloadsAndVerifies() throws IOException {
        Artifact a = http.put("/f.bin", data);
        Path target = dir.resolve("f.bin");
        dl.download(a, target, (d, t) -> { }, () -> false);
        assertArrayEquals(data, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("f.bin.part")));
    }

    @Test
    void resumesAPartialDownload() throws IOException {
        Artifact a = http.put("/f.bin", data);
        Files.write(dir.resolve("f.bin.part"), Arrays.copyOf(data, 1_000_000));
        dl.download(a, dir.resolve("f.bin"), (d, t) -> { }, () -> false);
        assertEquals("bytes=1000000-", http.lastRange);
        assertArrayEquals(data, Files.readAllBytes(dir.resolve("f.bin")));
    }

    @Test
    void restartsWhenTheServerIgnoresRange() throws IOException {
        Artifact a = http.put("/f.bin", data);
        http.honourRange = false;
        Files.write(dir.resolve("f.bin.part"), Arrays.copyOf(data, 1_000_000));
        dl.download(a, dir.resolve("f.bin"), (d, t) -> { }, () -> false);
        assertArrayEquals(data, Files.readAllBytes(dir.resolve("f.bin")));
    }

    @Test
    void rejectsWrongContent() {
        Artifact good = http.put("/f.bin", data);
        byte[] evil = data.clone();
        evil[5] ^= 1;
        http.files.put("/f.bin", evil);
        assertThrows(Downloader.ChecksumException.class,
                () -> dl.download(good, dir.resolve("f.bin"), (d, t) -> { }, () -> false));
        assertFalse(Files.exists(dir.resolve("f.bin")));
        assertFalse(Files.exists(dir.resolve("f.bin.part")));
    }

    @Test
    void keepsAnExistingMatchingFile() throws IOException {
        Artifact a = http.put("/f.bin", data);
        Files.write(dir.resolve("f.bin"), data);
        dl.download(a, dir.resolve("f.bin"), (d, t) -> { }, () -> false);
        assertEquals(0, http.requests.get());
    }
}
