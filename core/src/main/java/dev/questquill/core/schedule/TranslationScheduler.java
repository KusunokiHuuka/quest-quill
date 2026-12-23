package dev.questquill.core.schedule;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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

    /**
     * Who wants a piece of work, shared by its requests (first try, retries). Others can join it
     * ({@link #join}): it then runs at the highest priority asked for, and is cancelled only when
     * every group that wanted it is.
     */
    public static final class Tag {
        private Priority priority;
        private final Set<Object> groups = new HashSet<>();

        public Tag(Priority priority, Object group) {
            this.priority = priority;
            groups.add(group);
        }
    }

    private final class Job<T> implements Comparable<Job<?>> {
        final Priority priority;
        final long seq;
        final Tag tag;
        final Supplier<CompletableFuture<T>> task;
        final CompletableFuture<T> result;

        Job(Priority priority, Tag tag, Supplier<CompletableFuture<T>> task, CompletableFuture<T> result) {
            this.priority = priority;
            this.seq = TranslationScheduler.this.seq.incrementAndGet();
            this.tag = tag;
            this.task = task;
            this.result = result;
        }

        /** The same work, last in line at another priority. */
        Job<T> at(Priority p) {
            return new Job<>(p, tag, task, result);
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
        this.dispatcher = new Thread(this::run, "questquill-dispatcher");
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
        return submit(new Tag(priority, group), task);
    }

    /** {@link #submit(Priority, Object, Supplier)} for work others may {@link #join}. */
    public <T> CompletableFuture<T> submit(Tag tag, Supplier<CompletableFuture<T>> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        synchronized (tag) {
            add(new Job<>(tag.priority, tag, task, result));
        }
        return result;
    }

    private void add(Job<?> job) {
        queue.add(job);
        if (closed && queue.remove(job)) { // closed before or while adding: nobody would take it
            job.result.completeExceptionally(new CancellationException("scheduler closed"));
        }
    }

    /**
     * {@code group} wants the work of {@code tag} too. If it is more urgent, its requests still in
     * the queue move up, and later ones go there at once.
     */
    public void join(Tag tag, Priority priority, Object group) {
        synchronized (tag) {
            tag.groups.add(group);
            if (priority.compareTo(tag.priority) >= 0) {
                return;
            }
            tag.priority = priority;
            List<Job<?>> waiting = new ArrayList<>();
            for (Job<?> j : queue) {
                if (j.tag == tag && queue.remove(j)) {
                    waiting.add(j);
                }
            }
            waiting.sort(null); // the queue's iterator has no order
            waiting.forEach(j -> add(j.at(priority)));
        }
    }

    /**
     * Cancels jobs of {@code group} that have not started, unless another group wants them too.
     * Running requests finish.
     */
    public int cancelGroup(Object group) {
        List<Job<?>> cancelled = new ArrayList<>();
        for (Job<?> j : queue) {
            synchronized (j.tag) {
                j.tag.groups.remove(group); // already gone for the second job of the same work
                if (j.tag.groups.isEmpty() && queue.remove(j)) {
                    cancelled.add(j);
                }
            }
        }
        cancelled.forEach(j -> j.result.completeExceptionally(new CancellationException("cancelled")));
        return cancelled.size();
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
