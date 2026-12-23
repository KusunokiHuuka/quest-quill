package dev.questquill.core.schedule;

import dev.questquill.core.schedule.TranslationScheduler.Priority;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TranslationSchedulerTest {
    @Test
    void interactiveJumpsAheadAndConcurrencyIsBounded() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<Void> gate = new CompletableFuture<>();
            List<String> order = new CopyOnWriteArrayList<>();
            // Occupies the only slot until the gate opens.
            CompletableFuture<String> blocker = s.submit(Priority.BATCH, null, () -> gate.thenApply(v -> "blocker"));
            Thread.sleep(100);
            CompletableFuture<String> b1 = s.submit(Priority.BATCH, null, () -> record(order, "b1"));
            CompletableFuture<String> b2 = s.submit(Priority.BATCH, null, () -> record(order, "b2"));
            CompletableFuture<String> i1 = s.submit(Priority.INTERACTIVE, null, () -> record(order, "i1"));
            gate.complete(null);
            CompletableFuture.allOf(blocker, b1, b2, i1).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("i1", "b1", "b2"), order);
        }
    }

    @Test
    void cancelGroupDropsQueuedJobs() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<Void> gate = new CompletableFuture<>();
            s.submit(Priority.BATCH, null, () -> gate.thenApply(v -> "x"));
            Thread.sleep(100);
            Object chapter = new Object();
            CompletableFuture<String> queued = s.submit(Priority.BATCH, chapter, () -> CompletableFuture.completedFuture("never"));
            assertEquals(1, s.cancelGroup(chapter));
            gate.complete(null);
            assertThrows(CancellationException.class, () -> queued.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void taskExceptionsFailTheFutureAndFreeTheSlot() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<String> bad = s.submit(Priority.BATCH, null, () -> {
                throw new IllegalStateException("boom");
            });
            assertThrows(ExecutionException.class, () -> bad.get(5, TimeUnit.SECONDS));
            assertEquals("ok", s.submit(Priority.BATCH, null, () -> CompletableFuture.completedFuture("ok")).get(5, TimeUnit.SECONDS));
        }
    }

    private static CompletableFuture<String> record(List<String> order, String name) {
        order.add(name);
        return CompletableFuture.completedFuture(name);
    }

    @Test
    void joinedWorkMovesUpAndOutlivesTheFirstGroup() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<Void> gate = new CompletableFuture<>();
            List<String> order = new CopyOnWriteArrayList<>();
            s.submit(Priority.BATCH, null, () -> gate.thenApply(v -> "blocker"));
            Thread.sleep(100);
            TranslationScheduler.Tag shared = new TranslationScheduler.Tag(Priority.BATCH, "chapter");
            CompletableFuture<String> b1 = s.submit(Priority.BATCH, "chapter", () -> record(order, "b1"));
            CompletableFuture<String> b2 = s.submit(Priority.BATCH, "other", () -> record(order, "b2"));
            CompletableFuture<String> mine = s.submit(shared, () -> record(order, "mine"));
            s.join(shared, Priority.INTERACTIVE, "quest");
            assertEquals(1, s.cancelGroup("chapter"), "only b1: the quest still wants the other");
            gate.complete(null);
            CompletableFuture.allOf(b2, mine).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("mine", "b2"), order);
            assertThrows(CancellationException.class, () -> b1.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void joinedWorkIsCancelledWithItsLastGroup() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<Void> gate = new CompletableFuture<>();
            s.submit(Priority.BATCH, null, () -> gate.thenApply(v -> "blocker"));
            Thread.sleep(100);
            TranslationScheduler.Tag shared = new TranslationScheduler.Tag(Priority.INTERACTIVE, "quest");
            CompletableFuture<String> f = s.submit(shared, () -> CompletableFuture.completedFuture("never"));
            s.join(shared, Priority.BATCH, "chapter");
            assertEquals(0, s.cancelGroup("quest"));
            assertEquals(1, s.cancelGroup("chapter"));
            gate.complete(null);
            assertThrows(CancellationException.class, () -> f.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void severalJobsOfOneTagMoveAndCancelTogether() throws Exception {
        try (TranslationScheduler s = new TranslationScheduler(1)) {
            CompletableFuture<Void> gate = new CompletableFuture<>();
            List<String> order = new CopyOnWriteArrayList<>();
            s.submit(Priority.BATCH, null, () -> gate.thenApply(v -> "blocker"));
            Thread.sleep(100);
            CompletableFuture<String> other = s.submit(Priority.BATCH, "other", () -> record(order, "other"));
            TranslationScheduler.Tag moved = new TranslationScheduler.Tag(Priority.BATCH, "chapter");
            TranslationScheduler.Tag dropped = new TranslationScheduler.Tag(Priority.BATCH, "chapter");
            CompletableFuture<?>[] kept = new CompletableFuture<?>[3];
            for (int i = 0; i < 3; i++) {
                String name = "p" + i;
                kept[i] = s.submit(moved, () -> record(order, name));
                s.submit(dropped, () -> record(order, "never"));
            }
            s.join(moved, Priority.INTERACTIVE, "quest");
            assertEquals(3, s.cancelGroup("chapter"));
            gate.complete(null);
            CompletableFuture.allOf(kept).get(5, TimeUnit.SECONDS);
            other.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("p0", "p1", "p2", "other"), order);
        }
    }
}
