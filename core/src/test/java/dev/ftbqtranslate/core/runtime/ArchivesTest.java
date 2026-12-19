package dev.ftbqtranslate.core.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchivesTest {
    @TempDir
    Path dir;

    @Test
    void unzips() throws IOException {
        Path zip = dir.resolve("a.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip))) {
            z.putNextEntry(new ZipEntry("llama-server.exe"));
            z.write("exe".getBytes(StandardCharsets.UTF_8));
            z.putNextEntry(new ZipEntry("sub/ggml.dll"));
            z.write("dll".getBytes(StandardCharsets.UTF_8));
        }
        Archives.extract(zip, dir.resolve("out"));
        assertEquals("exe", Files.readString(dir.resolve("out/llama-server.exe")));
        assertEquals("dll", Files.readString(dir.resolve("out/sub/ggml.dll")));
    }

    @Test
    void zipSlipIsRejected() throws IOException {
        Path zip = dir.resolve("evil.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip))) {
            z.putNextEntry(new ZipEntry("../escaped.txt"));
            z.write(1);
        }
        assertThrows(IOException.class, () -> Archives.extract(zip, dir.resolve("out")));
        assertFalse(Files.exists(dir.resolve("escaped.txt")));
    }

    @Test
    void untarsFilesDirsPaxNamesAndSymlinks() throws IOException {
        String longName = "build/" + "x".repeat(120) + "/libggml.so.0";
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "build/", '5', new byte[0], 0755, "");
        entry(tar, "build/bin/llama-server", '0', "elf".getBytes(StandardCharsets.UTF_8), 0755, "");
        pax(tar, longName);
        entry(tar, "ignored-short-name", '0', "lib".getBytes(StandardCharsets.UTF_8), 0644, "");
        entry(tar, "build/bin/libllama.so", '2', new byte[0], 0777, "llama-server");
        tar.write(new byte[1024]);
        Path tgz = dir.resolve("a.tar.gz");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(tgz))) {
            o.write(tar.toByteArray());
        }
        Path out = dir.resolve("out");
        Archives.extract(tgz, out);
        assertEquals("elf", Files.readString(out.resolve("build/bin/llama-server")));
        assertEquals("lib", Files.readString(out.resolve(longName)));
        assertTrue(Files.exists(out.resolve("build/bin/libllama.so")));
    }

    @Test
    void tarTraversalIsRejected() throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "../../evil", '0', "x".getBytes(StandardCharsets.UTF_8), 0644, "");
        tar.write(new byte[1024]);
        Path tgz = dir.resolve("evil.tar.gz");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(tgz))) {
            o.write(tar.toByteArray());
        }
        assertThrows(IOException.class, () -> Archives.extract(tgz, dir.resolve("out")));
    }

    @Test
    void tarSymlinkOutsideIsRejected() throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        entry(tar, "a/link", '2', new byte[0], 0777, "../../outside");
        tar.write(new byte[1024]);
        Path tgz = dir.resolve("evil2.tar.gz");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(tgz))) {
            o.write(tar.toByteArray());
        }
        assertThrows(IOException.class, () -> Archives.extract(tgz, dir.resolve("out")));
    }

    private static void pax(ByteArrayOutputStream tar, String path) throws IOException {
        String rec = " path=" + path + "\n";
        int len = rec.length() + 1;
        while (Integer.toString(len).length() + rec.length() != len) {
            len = Integer.toString(len).length() + rec.length();
        }
        byte[] data = (len + rec).getBytes(StandardCharsets.UTF_8);
        entry(tar, "PaxHeaders/x", 'x', data, 0644, "");
    }

    private static void entry(ByteArrayOutputStream tar, String name, char type, byte[] data, int mode, String link)
            throws IOException {
        byte[] h = new byte[512];
        put(h, 0, name, 100);
        put(h, 100, String.format("%07o", mode), 8);
        put(h, 108, "0000000", 8);
        put(h, 116, "0000000", 8);
        put(h, 124, String.format("%011o", data.length), 12);
        put(h, 136, "00000000000", 12);
        h[156] = (byte) type;
        put(h, 157, link, 100);
        put(h, 257, "ustar", 6);
        put(h, 263, "00", 2);
        for (int i = 148; i < 156; i++) {
            h[i] = ' ';
        }
        int sum = 0;
        for (byte b : h) {
            sum += b & 0xff;
        }
        put(h, 148, String.format("%06o", sum), 7);
        tar.write(h);
        tar.write(data);
        int pad = (512 - data.length % 512) % 512;
        tar.write(new byte[pad]);
    }

    private static void put(byte[] h, int off, String s, int len) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(b, 0, h, off, Math.min(b.length, len));
    }
}
