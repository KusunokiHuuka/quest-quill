package dev.ftbqtranslate.core.runtime;

import java.util.Locale;

/** Operating system and CPU architecture, as far as picking a llama.cpp build is concerned. */
public record Platform(Os os, Arch arch) {

    public enum Os { WINDOWS, LINUX, MACOS, OTHER }

    public enum Arch { X64, ARM64, OTHER }

    public static Platform current() {
        return of(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    static Platform of(String osName, String osArch) {
        String n = osName.toLowerCase(Locale.ROOT);
        Os os = n.startsWith("windows") ? Os.WINDOWS
                : n.contains("mac") || n.contains("darwin") ? Os.MACOS
                : n.contains("linux") ? Os.LINUX
                : Os.OTHER;
        String a = osArch.toLowerCase(Locale.ROOT);
        Arch arch = a.equals("amd64") || a.equals("x86_64") || a.equals("x64") ? Arch.X64
                : a.equals("aarch64") || a.equals("arm64") ? Arch.ARM64
                : Arch.OTHER;
        return new Platform(os, arch);
    }

    /** {@code llama-server.exe} on Windows, {@code llama-server} elsewhere. */
    public String executable(String name) {
        return os == Os.WINDOWS ? name + ".exe" : name;
    }

    @Override
    public String toString() {
        return os.name().toLowerCase(Locale.ROOT) + "-" + arch.name().toLowerCase(Locale.ROOT);
    }
}
