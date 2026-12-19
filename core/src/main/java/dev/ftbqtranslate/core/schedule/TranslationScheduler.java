package dev.ftbqtranslate.core.schedule;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Runs model requests with bounded concurrency, interactive requests first.
 *
 * <p>One low-priority daemon thread takes jobs from a priority queue and starts them when one of
 * {@code maxConcurrent} slots is free (match the server's {@code --parallel}). Jobs themselves are
 * asynchronous, so the thread only dispatches. Queued jobs of a group (a chapter batch) can be
 * cancelled.
 */
public final class TranslationScheduler implements AutoCloseable {

    public enum Priority {
        /** The quest the player is looking at. */
        INTERACTIVE,
        /** Background work such as a whole chapter. */
        BATCH
    }

    private final class Job<T> implements Comparable<Job<?>> {
        final Priority priority;
        final long seq;
        final Object group;
        final Supplier<CompletableFuture<T>> task;
        final CompletableFuture<T> result = new CompletableFuture<>();

        Job(Priority priority, long seq, Object group, Supplier<CompletableFuture<T>> task) {
            this.priority = priority;
            this.seq = seq;
            this.group = group;
            this.task = task;
        }

        @Override
        public int compareTo(Job<?> o) {
            int c = priority.compareTo(o.priority);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }

        void start() {
            CompletableFuture<T> f;
            try {
                f = Objects.requireNonNull(task.get(), "task returned null");
            } catch (Throwable t) {
                f = CompletableFuture.failedFuture(t);
            }
            f.whenComplete((v, err) -> {
                slots.release();
                if (err != null) {
                    result.completeExceptionally(err);
                } else {
                    result.complete(v);
                }
            });
        }
    }

    private final PriorityBlockingQueue<Job<?>> queue = new PriorityBlockingQueue<>();
    private final Semaphore slots;
    private final AtomicLong seq = new AtomicLong();
    private final Thread dispatcher;
    private volatile boolean closed;

    public TranslationScheduler(int maxConcurrent) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrent must be >= 1");
        }
        this.slots = new Semaphore(maxConcurrent);
        this.dispatcher = new Thread(this::run, "ftbqtranslate-dispatcher");
        dispatcher.setDaemon(true);
        dispatcher.setPriority(Thread.MIN_PRIORITY);
        dispatcher.start();
    }

    /**
     * Queues a job. {@code task} is called on the dispatcher thread when a slot is free; it must
     * return quickly with a future.
     *
     * @param group tag for {@link #cancelGroup}, or null
     */
    public <T> CompletableFuture<T> submit(Priority priority, Object group, Supplier<CompletableFuture<T>> task) {
        Job<T> job = new Job<>(priority, seq.incrementAndGet(), group, task);
        if (closed) {
            job.result.completeExceptionally(new CancellationException("scheduler closed"));
            return job.result;
        }
        queue.add(job);
        return job.result;
    }

    /** Cancels jobs of {@code group} that have not started. Running requests finish. */
    public int cancelGroup(Object group) {
        int n = 0;
        for (Job<?> j : queue) {
            if (Objects.equals(j.group, group) && queue.remove(j)) {
                j.result.completeExceptionally(new CancellationException("cancelled"));
                n++;
            }
        }
        return n;
    }

    /** Jobs waiting for a slot. */
    public int queued() {
        return queue.size();
    }

    private void run() {
        try {
            while (!closed) {
                slots.acquire();
                Job<?> job;
                try {
                    job = queue.take();
                } catch (InterruptedException e) {
                    slots.release();
                    throw e;
                }
                job.start();
            }
        } catch (InterruptedException e) {
            // closing
        }
    }

    @Override
    public void close() {
        closed = true;
        dispatcher.interrupt();
        Job<?> j;
        while ((j = queue.poll()) != null) {
            j.result.completeExceptionally(new CancellationException("scheduler closed"));
        }
    }
}
