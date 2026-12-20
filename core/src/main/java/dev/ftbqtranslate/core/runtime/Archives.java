package dev.ftbqtranslate.core.runtime;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts the llama.cpp release archives: {@code .zip} (Windows) and {@code .tar.gz} (Linux,
 * macOS). Entries that would land outside the target folder are rejected.
 */
public final class Archives {
    private Archives() {
    }

    public static void extract(Path archive, Path dest) throws IOException {
        String name = archive.getFileName().toString();
        Files.createDirectories(dest);
        if (name.endsWith(".zip")) {
            unzip(archive, dest);
        } else if (name.endsWith(".tar.gz") || name.endsWith(".tgz")) {
            untarGz(archive, dest);
        } else {
            throw new IOException("unknown archive type: " + name);
        }
    }

    private static void unzip(Path archive, Path dest) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                Path out = resolve(dest, e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zin, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Minimal ustar/GNU/pax reader: regular files, directories and symbolic links. */
    private static void untarGz(Path archive, Path dest) throws IOException {
        try (InputStream in = new BufferedInputStream(new GZIPInputStream(Files.newInputStream(archive), 1 << 16))) {
            byte[] header = new byte[512];
            String longName = null;
            String longLink = null;
            while (true) {
                if (!readFully(in, header)) {
                    return;
                }
                if (isZeroBlock(header)) {
                    return;
                }
                String name = longName != null ? longName : headerName(header);
                String link = longLink != null ? longLink : cString(header, 157, 100);
                longName = null;
                longLink = null;
                long size = octal(header, 124, 12);
                int mode = (int) octal(header, 100, 8);
                char type = (char) header[156];
                switch (type) {
                    case 'L' -> longName = cString(readBytes(in, size), 0, (int) size);
                    case 'K' -> longLink = cString(readBytes(in, size), 0, (int) size);
                    case 'x' -> {
                        String[] pax = paxPathAndLink(readBytes(in, size));
                        longName = pax[0];
                        longLink = pax[1];
                    }
                    case 'g' -> skip(in, size);
                    case '5' -> {
                        if (!isRoot(name)) { // "./" in archives made with tar -C dir .
                            Files.createDirectories(resolve(dest, name));
                        }
                        skip(in, size);
                    }
                    case '2' -> {
                        Path out = resolve(dest, name);
                        Path target = out.getParent().resolve(link).normalize();
                        if (!target.startsWith(dest.normalize()) || Path.of(link).isAbsolute()) {
                            throw new IOException("symlink points outside the archive: " + name + " -> " + link);
                        }
                        Files.createDirectories(out.getParent());
                        Files.deleteIfExists(out);
                        try {
                            Files.createSymbolicLink(out, Path.of(link));
                        } catch (UnsupportedOperationException | IOException e) {
                            // no symlink permission (Windows): copy later if the target exists
                            if (Files.isRegularFile(target)) {
                                Files.copy(target, out);
                            }
                        }
                        skip(in, size);
                    }
                    case '0', '\0', '7' -> {
                        Path out = resolve(dest, name);
                        Files.createDirectories(out.getParent());
                        try (OutputStream os = Files.newOutputStream(out)) {
                            copyN(in, os, size);
                        }
                        skipPadding(in, size);
                        setMode(out, mode);
                        continue;
                    }
                    default -> skip(in, size);
                }
                if (type == 'L' || type == 'K' || type == 'x') {
                    skipPadding(in, size);
                }
            }
        }
    }

    private static boolean isRoot(String entry) {
        String clean = entry.replace('\\', '/');
        while (clean.startsWith("./")) {
            clean = clean.substring(2);
        }
        return clean.isEmpty() || clean.equals(".");
    }

    private static Path resolve(Path dest, String entry) throws IOException {
        String clean = entry.replace('\\', '/');
        while (clean.startsWith("./")) {
            clean = clean.substring(2);
        }
        Path out = dest.resolve(clean).normalize();
        if (clean.isEmpty() || clean.startsWith("/") || !out.startsWith(dest.normalize())) {
            throw new IOException("archive entry outside the target folder: " + entry);
        }
        return out;
    }

    private static String headerName(byte[] h) {
        String name = cString(h, 0, 100);
        String magic = cString(h, 257, 6);
        if (magic.startsWith("ustar")) {
            String prefix = cString(h, 345, 155);
            if (!prefix.isEmpty()) {
                name = prefix + "/" + name;
            }
        }
        return name;
    }

    private static String[] paxPathAndLink(byte[] data) {
        String path = null;
        String link = null;
        int i = 0;
        while (i < data.length) {
            int sp = indexOf(data, (byte) ' ', i);
            if (sp < 0) {
                break;
            }
            int len = Integer.parseInt(new String(data, i, sp - i, StandardCharsets.US_ASCII));
            String record = new String(data, sp + 1, len - (sp - i) - 2, StandardCharsets.UTF_8);
            int eq = record.indexOf('=');
            if (eq > 0) {
                String k = record.substring(0, eq);
                String v = record.substring(eq + 1);
                if (k.equals("path")) {
                    path = v;
                } else if (k.equals("linkpath")) {
                    link = v;
                }
            }
            i += len;
        }
        return new String[]{path, link};
    }

    private static void setMode(Path file, int mode) {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view == null || (mode & 0111) == 0) {
            return;
        }
        try {
            Set<PosixFilePermission> perms = EnumSet.copyOf(view.readAttributes().permissions());
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            if ((mode & 0010) != 0) {
                perms.add(PosixFilePermission.GROUP_EXECUTE);
            }
            if ((mode & 0001) != 0) {
                perms.add(PosixFilePermission.OTHERS_EXECUTE);
            }
            view.setPermissions(perms);
        } catch (IOException ignored) {
            // best effort; the installer checks that llama-server is executable
        }
    }

    private static boolean isZeroBlock(byte[] b) {
        for (byte x : b) {
            if (x != 0) {
                return false;
            }
        }
        return true;
    }

    private static String cString(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && end < b.length && b[end] != 0) {
            end++;
        }
        return new String(b, off, end - off, StandardCharsets.UTF_8).strip();
    }

    private static long octal(byte[] b, int off, int len) throws IOException {
        if ((b[off] & 0x80) != 0) {
            // GNU base-256 for large sizes
            long v = b[off] & 0x7f;
            for (int i = 1; i < len; i++) {
                v = (v << 8) | (b[off + i] & 0xff);
            }
            return v;
        }
        String s = cString(b, off, len);
        if (s.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            throw new IOException("bad tar header number: " + s);
        }
    }

    private static int indexOf(byte[] b, byte x, int from) {
        for (int i = from; i < b.length; i++) {
            if (b[i] == x) {
                return i;
            }
        }
        return -1;
    }

    private static boolean readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) {
                if (off == 0) {
                    return false;
                }
                throw new EOFException("truncated tar header");
            }
            off += n;
        }
        return true;
    }

    private static byte[] readBytes(InputStream in, long size) throws IOException {
        if (size > 1 << 20) {
            throw new IOException("tar metadata entry too large: " + size);
        }
        byte[] b = new byte[(int) size];
        if (size > 0 && !readFully(in, b)) {
            throw new EOFException("truncated tar entry");
        }
        return b;
    }

    private static void copyN(InputStream in, OutputStream out, long n) throws IOException {
        byte[] buf = new byte[1 << 16];
        long left = n;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) {
                throw new EOFException("truncated tar entry");
            }
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static void skip(InputStream in, long size) throws IOException {
        long total = size + padding(size);
        while (total > 0) {
            long s = in.skip(total);
            if (s <= 0) {
                if (in.read() < 0) {
                    throw new EOFException("truncated tar entry");
                }
                s = 1;
            }
            total -= s;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long pad = padding(size);
        while (pad > 0) {
            long s = in.skip(pad);
            if (s <= 0) {
                if (in.read() < 0) {
                    throw new EOFException("truncated tar padding");
                }
                s = 1;
            }
            pad -= s;
        }
    }

    private static long padding(long size) {
        long r = size % 512;
        return r == 0 ? 0 : 512 - r;
    }
}
