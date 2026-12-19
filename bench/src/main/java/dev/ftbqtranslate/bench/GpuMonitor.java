package dev.ftbqtranslate.bench;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Polls total GPU memory use with nvidia-smi. */
final class GpuMonitor implements AutoCloseable {
    private final Thread thread;
    private volatile boolean running = true;
    private volatile long peakMiB;

    GpuMonitor() {
        thread = new Thread(() -> {
            while (running) {
                peakMiB = Math.max(peakMiB, usedMiB());
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "gpu-monitor");
        thread.setDaemon(true);
        thread.start();
    }

    long peakMiB() {
        return peakMiB;
    }

    /** Total memory used on GPU 0, or -1 when nvidia-smi is unavailable. */
    static long usedMiB() {
        try {
            Process p = new ProcessBuilder("nvidia-smi", "--query-gpu=memory.used", "--format=csv,noheader,nounits")
                    .redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = r.readLine();
                p.waitFor();
                return line == null ? -1 : Long.parseLong(line.trim());
            }
        } catch (Exception e) {
            return -1;
        }
    }

    @Override
    public void close() {
        running = false;
        thread.interrupt();
    }
}
