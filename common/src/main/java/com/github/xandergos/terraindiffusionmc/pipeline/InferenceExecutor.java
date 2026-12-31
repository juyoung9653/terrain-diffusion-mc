package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.ArrayList;
import java.util.List;


/** One native inference lane, with independently closable world/preview lifetimes. */
public final class InferenceExecutor {
    private final Object lock = new Object();
    private final Set<Scope> scopes = new HashSet<>();
    public enum Priority { FOREGROUND, NORMAL, BACKGROUND }
    private final List<TrackedTask<?>> queue = new ArrayList<>();
    private final Thread worker;
    // At most one detached CPU job, plus one native read building the next tile.
    // The next handoff waits for the previous publication, so no raster backlog grows.
    private final java.util.concurrent.ExecutorService postWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("terrain-diffusion-finish").factory());
    private TrackedTask<?> finishing;
    private long nextReadStart, postStarted, overlapNanos, overlapTasks, postNanos, postWaitNanos, barrierWaitNanos;
    private int urgentStreak;
    private long selectionPass;
    private long submitted, completed, cancelled, queueNanos, executionNanos, maxQueueNanos;
    private static final int MAX_URGENT_STREAK = 8;
    private volatile boolean accepting = true;
    private int active;

    public InferenceExecutor(String threadName) {
        worker = new Thread(this::work, threadName);
        worker.setDaemon(true);
        worker.start();
    }

    private void work() {
        for (;;) {
            TrackedTask<?> task;
            synchronized (lock) {
                for (;;) {
                    if (!queue.isEmpty()) {
                        int previousStreak = urgentStreak;
                        task = selectNext();
                        // Do not skip a ground read, a preview, or a seed barrier to find
                        // a convenient second tile. Preserve the scheduler's selection.
                        if (finishing == null || task.follows(finishing)) break;
                        urgentStreak = previousStreak;
                    } else if (!accepting && finishing == null) {
                        postWorker.shutdown();
                        return;
                    }
                    // Count a barrier wait only while work is queued. An idle lane is not blocked.
                    boolean blocked = !queue.isEmpty() && finishing != null;
                    long waitStart = blocked ? System.nanoTime() : 0;
                    try { lock.wait(); } catch (InterruptedException ignored) { }
                    if (blocked) {
                        long waited = System.nanoTime() - waitStart;
                        barrierWaitNanos += waited;
                        postWaitNanos += waited;
                    }
                }
                queue.remove(task);
                // Mark selection while holding the lock: close cannot mistake an active wrapper for queued work.
                task.started = true;
                task.scope.running++;
                active++;
            }
            task.run();
        }
    }

    private TrackedTask<?> selectNext() {
        TrackedTask<?> oldest = queue.get(0);
        if (urgentStreak >= MAX_URGENT_STREAK) { urgentStreak = 0; return oldest; }
        TrackedTask<?> best = oldest;
        long pass = ++selectionPass;
        for (TrackedTask<?> candidate : queue) {
            // A scope appends tasks in nondecreasing epoch order. Only tasks in
            // its first remaining epoch may run before its next seed barrier.
            Scope scope = candidate.scope;
            if (scope.lastSelectionPass != pass) {
                scope.lastSelectionPass = pass;
                scope.firstQueuedEpoch = candidate.epoch;
            }
            if (candidate.epoch != scope.firstQueuedEpoch) continue;
            if (candidate.priority.ordinal() < best.priority.ordinal()) best = candidate;
            if (best.priority == Priority.FOREGROUND) break;
        }
        if (best != oldest) urgentStreak++; else urgentStreak = 0;
        return best;
    }

    /** Promotion changes scheduling only; a task can never cross a seed/order barrier. */
    public void promote(FutureTask<?> future, Priority priority) {
        synchronized (lock) {
            if (future instanceof InferenceExecutor.TrackedTask<?> task && !task.started
                    && priority.ordinal() < task.priority.ordinal()) task.priority = priority;
        }
    }

    public Scope openScope() {
        synchronized (lock) {
            if (!accepting) throw new CancellationException("Terrain inference is stopping");
            Scope scope = new Scope();
            scopes.add(scope);
            return scope;
        }
    }

    /** Counts executing wrappers, even when their Future has already been cancelled. */
    public record Snapshot(int active, int queued, boolean accepting, long submitted, long completed,
                           long cancelled, long queueNanos, long executionNanos, long maxQueueNanos,
                           long postNanos, long overlapNanos, long overlapTasks,
                           long postWaitNanos, long barrierWaitNanos) { }

    public void resetMetrics() {
        synchronized (lock) { submitted = completed = cancelled = queueNanos = executionNanos = maxQueueNanos = postNanos = overlapNanos = overlapTasks = postWaitNanos = barrierWaitNanos = 0; }
    }

    public Snapshot snapshot() {
        synchronized (lock) {
            int queued = scopes.stream().mapToInt(scope -> scope.tasks.size() - scope.running).sum();
            return new Snapshot(active, queued, accepting, submitted, completed, cancelled, queueNanos, executionNanos,
                    maxQueueNanos, postNanos, overlapNanos, overlapTasks, postWaitNanos, barrierWaitNanos);
        }
    }

    public void shutdownAndDrain() {
        synchronized (lock) {
            accepting = false;
            for (Scope scope : Set.copyOf(scopes)) scope.close();
            lock.notifyAll(); // Never interrupt an OrtSession.run call.
        }
        boolean interrupted = false;
        for (;;) {
            try {
                worker.join();
                break;
            } catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    public final class Scope {
        private final Set<TrackedTask<?>> tasks = new HashSet<>();
        private volatile boolean open = true;
        private int running;
        private long epoch;
        private long lastSelectionPass, firstQueuedEpoch;

        private Scope() { }

        public void requireOpen() {
            // Cached terrain reads only need lifecycle visibility. Task admission and
            // closure still share lock, so no task can be admitted after closure.
            if (!open || !accepting) throw new CancellationException("Terrain inference scope is closed");
        }

        /** Unknown actions are ordering barriers, including seed/store mutations. */
        public <T> FutureTask<T> submit(Callable<T> action) {
            synchronized (lock) {
                epoch++;
                FutureTask<T> result = enqueue(action, Priority.NORMAL, epoch);
                epoch++;
                return result;
            }
        }

        /** Read/inference work may be reordered only between explicit barriers. */
        public <T> FutureTask<T> submit(Priority priority, Callable<T> action) {
            synchronized (lock) { return enqueue(action, priority, epoch); }
        }

        /** Prepare on the model thread. Finish on a serial CPU worker, in dispatch order.
         * Once prepared, the completion must run even on cancellation to release its inputs. */
        <T> FutureTask<T> submitPipelined(Priority priority, Callable<Callable<T>> prepare) {
            synchronized (lock) {
                requireOpen();
                return admit(new TrackedTask<>(this, null, priority, epoch, prepare));
            }
        }

        public boolean submitIfIdle(Callable<Void> action) {
            synchronized (lock) {
                if (!open || !accepting || active != 0 || !queue.isEmpty()) return false;
                enqueue(action, Priority.BACKGROUND, epoch);
                return true;
            }
        }

        private <T> FutureTask<T> enqueue(Callable<T> action, Priority priority, long epoch) {
            requireOpen();
            return admit(new TrackedTask<>(this, action, priority, epoch, null));
        }

        private <T> FutureTask<T> admit(TrackedTask<T> task) {
            tasks.add(task);
            queue.add(task);
            submitted++;
            lock.notifyAll();
            return task;
        }

        /** Release callers and remove queued work; running native work is allowed to return. */
        public void close() {
            synchronized (lock) {
                open = false;
                for (TrackedTask<?> task : Set.copyOf(tasks)) {
                    task.cancel(false);
                    if (!task.started) {
                        queue.remove(task);
                        cancelled++;
                        tasks.remove(task);
                    }
                }
                if (tasks.isEmpty()) scopes.remove(this);
                lock.notifyAll();
            }
        }

        /** Must be called outside provider/session locks, and never from the inference worker. */
        public void awaitDrained() {
            boolean interrupted = false;
            synchronized (lock) {
                while (!tasks.isEmpty()) {
                    try { lock.wait(); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private final class TrackedTask<T> extends FutureTask<T> {
        private final Scope scope;
        private boolean started;
        private Priority priority;
        private final long epoch;
        private final long enqueued = System.nanoTime();

        private final Callable<Callable<T>> prepare;

        TrackedTask(Scope scope, Callable<T> action, Priority priority, long epoch,
                    Callable<Callable<T>> prepare) {
            super(prepare == null ? action : () -> { throw new AssertionError("missing preparation"); });
            this.scope = scope; this.priority = priority; this.epoch = epoch;
            this.prepare = prepare;
        }

        boolean follows(TrackedTask<?> previous) {
            return prepare != null && scope == previous.scope && epoch == previous.epoch;
        }

        @Override public void run() {
            long start = System.nanoTime();
            synchronized (lock) {
                long waited = start - enqueued;
                queueNanos += waited;
                maxQueueNanos = Math.max(maxQueueNanos, waited);
                if (!scope.open || !accepting) cancel(false);
                if (finishing != null && !isCancelled()) nextReadStart = start;
            }
            if (prepare == null || isCancelled()) {
                try { super.run(); } finally { complete(start, 0); }
                return;
            }

            Callable<T> finish;
            try {
                finish = prepare.call();
            } catch (Throwable failure) {
                awaitPrevious();
                setException(failure);
                complete(start, 0);
                return;
            }
            awaitPrevious();
            synchronized (lock) { finishing = this; }
            Runnable runFinish = () -> {
                long postStart = System.nanoTime();
                synchronized (lock) { postStarted = postStart; }
                try { set(finish.call()); }
                catch (Throwable failure) { setException(failure); }
                finally { complete(start, postStart); }
            };
            try { postWorker.execute(runFinish); }
            catch (java.util.concurrent.RejectedExecutionException stopped) { runFinish.run(); }
        }

        private void awaitPrevious() {
            synchronized (lock) {
                endOverlap();
                if (finishing == null) return;
                long waitStart = System.nanoTime();
                while (finishing != null) {
                    try { lock.wait(); } catch (InterruptedException ignored) { }
                }
                postWaitNanos += System.nanoTime() - waitStart;
            }
        }

        private void endOverlap() {
            if (nextReadStart != 0 && postStarted != 0) {
                overlapNanos += System.nanoTime() - Math.max(nextReadStart, postStarted);
                overlapTasks++;
            }
            nextReadStart = 0;
        }

        private void complete(long start, long postStart) {
            synchronized (lock) {
                endOverlap();
                if (finishing == this) {
                    postNanos += System.nanoTime() - postStart;
                    postStarted = 0;
                    finishing = null;
                }
                executionNanos += System.nanoTime() - start;
                completed++;
                if (isCancelled()) cancelled++;
                active--;
                scope.running--;
                scope.tasks.remove(this);
                if (!scope.open && scope.tasks.isEmpty()) scopes.remove(scope);
                lock.notifyAll();
            }
        }
    }
}
