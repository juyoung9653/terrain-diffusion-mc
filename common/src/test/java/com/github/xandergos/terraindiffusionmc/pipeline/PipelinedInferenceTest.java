package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static com.github.xandergos.terraindiffusionmc.pipeline.InferenceExecutor.Priority.FOREGROUND;

/** Model-free check of the single read lane, serial publication and lifetime barriers. */
public final class PipelinedInferenceTest {
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static void await(CountDownLatch gate) throws InterruptedException {
        check(gate.await(5, TimeUnit.SECONDS), "gate timed out");
    }

    private static void ordered() throws Exception {
        var lane = new InferenceExecutor("pipeline-test");
        var scope = lane.openScope();
        var entered = new CountDownLatch(1);
        var next = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondFinish = new CountDownLatch(1);
        var finalRelease = new CountDownLatch(1);
        var log = new CopyOnWriteArrayList<String>();
        var first = scope.submitPipelined(FOREGROUND, () -> {
            log.add("read1");
            Thread model = Thread.currentThread();
            return () -> {
                check(Thread.currentThread() != model, "post used the model thread");
                entered.countDown();
                await(release);
                log.add("publish1");
                return 1;
            };
        });
        await(entered);
        var second = scope.submitPipelined(FOREGROUND, () -> {
            log.add("read2");
            next.countDown();
            return () -> {
                secondFinish.countDown();
                await(finalRelease);
                log.add("publish2");
                return 2;
            };
        });
        var seed = scope.submit(() -> log.add("seed"));
        var last = scope.submitPipelined(FOREGROUND, () -> {
            log.add("read3");
            return () -> log.add("publish3");
        });
        await(next);
        check(!first.isDone() && !second.isDone(), "publication must be serial");
        check(lane.snapshot().active()==2 && lane.snapshot().queued()==2, "one read and one post");
        release.countDown();
        await(secondFinish);
        check(first.get() == 1 && !seed.isDone() && !last.isDone(), "seed raced pending post");
        finalRelease.countDown();
        check(second.get()==2 && seed.get() && last.get(), "result");
        scope.awaitDrained();
        check(log.equals(List.of("read1","read2","publish1","publish2","seed","read3","publish3")), log.toString());
        var stats = lane.snapshot();
        check(stats.overlapTasks()==1 && stats.overlapNanos()>0 && stats.postNanos()>=stats.overlapNanos(),
                "post timing " + stats);
        lane.shutdownAndDrain();
    }

    private static void cancelled() throws Exception {
        var lane = new InferenceExecutor("pipeline-cancel");
        var scope = lane.openScope();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var first = scope.submitPipelined(FOREGROUND, () -> () -> {
            entered.countDown();
            await(release);
            return calls.incrementAndGet();
        });
        await(entered);
        var secondEntered = new CountDownLatch(1);
        var second = scope.submitPipelined(FOREGROUND, () -> {
            secondEntered.countDown();
            return calls::incrementAndGet;
        });
        await(secondEntered);
        var queued = scope.submitPipelined(FOREGROUND, () -> calls::incrementAndGet);
        scope.close();
        check(first.isCancelled() && second.isCancelled() && queued.isCancelled(), "cancel callers");
        var reopened = lane.openScope();
        var reopenedRead = reopened.submit(() -> calls.get());
        check(!reopenedRead.isDone() && lane.snapshot().active()==2, "old post must drain first");
        release.countDown();
        scope.awaitDrained();
        check(reopenedRead.get(5,TimeUnit.SECONDS)==2, "finish both prepared jobs, never start queued one");
        lane.shutdownAndDrain();
    }

    private static void failures() throws Exception {
        var lane = new InferenceExecutor("pipeline-failure");
        var scope = lane.openScope();
        for (boolean nativeFailure : new boolean[]{true,false}) {
            var task = scope.<Integer>submitPipelined(FOREGROUND, () -> {
                if (nativeFailure) throw new IllegalArgumentException("input");
                return () -> { throw new IllegalStateException("output"); };
            });
            try {
                task.get(5,TimeUnit.SECONDS);
                throw new AssertionError("failure swallowed");
            } catch (ExecutionException e) {
                check(e.getCause().getMessage().equals(nativeFailure ? "input" : "output"), "exception source");
            }
        }
        check(scope.submitPipelined(FOREGROUND, () -> () -> 42).get(5,TimeUnit.SECONDS)==42, "lane recovery");
        lane.shutdownAndDrain();
    }

    public static void main(String[] args) throws Exception {
        ordered();
        cancelled();
        failures();
        System.out.println("PASS pipelined native reads, ordered CPU publication, cancellation, seed barrier and recovery");
    }
}
