package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Request FULL columns in encounter order from a background thread. The server
 * keeps ticking during generation. The caller must release any cubic viewers
 * and close this window on the server thread, including on exceptional exits.
 * Each window owns its tickets independently, including at overlapping coordinates.
 */
public final class RegionTicketWindow implements AutoCloseable {
    private static final TicketType<Long> TYPE =
            TicketType.create("td-region-window", Comparator.<Long>naturalOrder());
    private static final int RADIUS = 2; // Ticket level 31, matching a forced column.
    private static final AtomicLong NEXT_ID = new AtomicLong();

    private final ServerLevel level;
    private final Long owner = NEXT_ID.incrementAndGet();
    private final LinkedHashSet<ChunkPos> held = new LinkedHashSet<>();
    private ChunkPos pending;
    private boolean closed;

    private RegionTicketWindow(ServerLevel level) {
        this.level = level;
    }

    /** Off-thread only. Finish each FULL request and ticket before requesting the next column. */
    public static RegionTicketWindow loadOrdered(ServerLevel level, Iterable<ChunkPos> columns,
            long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
        return loadOrdered(level, columns, timeout, unit, ignored -> {});
    }

    /** The optional server-thread callback may enqueue a cubic viewer. The caller owns its cleanup. */
    public static RegionTicketWindow loadOrdered(ServerLevel level, Iterable<ChunkPos> columns,
            long timeout, TimeUnit unit, Consumer<ChunkPos> afterTicket)
            throws InterruptedException, ExecutionException, TimeoutException {
        var server = level.getServer();
        if (server.isSameThread()) throw new IllegalStateException("FULL requests must run off the server thread");
        Objects.requireNonNull(afterTicket);
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        var window = new RegionTicketWindow(level);
        try {
            for (ChunkPos column : columns) {
                if (!server.isRunning()) throw new IllegalStateException("Server is stopping");
                if (deadline - System.nanoTime() <= 0) throw new TimeoutException("Column load timeout");
                // Hold level 33 until the level 31 ticket is installed. The short-lived
                // ticket created by getChunkFuture can expire while generation is busy.
                CompletableFuture.runAsync(() -> window.reserve(column), server)
                        .get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                // On the server thread getChunkFuture would internally call managedBlock.
                level.getChunkSource().getChunkFuture(column.x, column.z, ChunkStatus.FULL, true)
                        .thenAcceptAsync(result -> {
                            if (window.closed) return;
                            if (!server.isRunning()) throw new IllegalStateException("Server is stopping");
                            result.orElseThrow(() -> new IllegalStateException("Missing FULL column " + column
                                    + ": " + result.getError()));
                            boolean added = window.register(column);
                            window.releaseReservation();
                            if (added) afterTicket.accept(column);
                        }, server).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
            return window;
        } catch (InterruptedException | ExecutionException | TimeoutException | RuntimeException | Error failure) {
            // A late future may complete after this cleanup. Both actions run on the same thread.
            server.execute(window::close);
            throw failure;
        }
    }

    private void reserve(ChunkPos column) {
        requireServerThread(level);
        if (closed) return;
        if (!level.getServer().isRunning()) throw new IllegalStateException("Server is stopping");
        pending = Objects.requireNonNull(column);
        level.getChunkSource().addRegionTicket(TYPE, column, 0, -owner);
    }

    private void releaseReservation() {
        if (pending == null) return;
        level.getChunkSource().removeRegionTicket(TYPE, pending, 0, -owner);
        pending = null;
    }

    private boolean register(ChunkPos column) {
        requireServerThread(level);
        // Record first so even a hook throwing after insertion is rolled back.
        if (!held.add(Objects.requireNonNull(column))) return false;
        level.getChunkSource().addRegionTicket(TYPE, column, RADIUS, owner);
        return true;
    }

    /** Attempt every removal. A subsequent close retries only failed removals. */
    @Override
    public void close() {
        requireServerThread(level);
        closed = true;
        Throwable failure = null;
        try {
            releaseReservation();
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        for (var it = held.iterator(); it.hasNext();) {
            ChunkPos column = it.next();
            try {
                level.getChunkSource().removeRegionTicket(TYPE, column, RADIUS, owner);
                it.remove();
            } catch (RuntimeException | Error problem) {
                if (failure == null) failure = problem;
                else if (problem != failure) failure.addSuppressed(problem);
            }
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof Error error) throw error;
    }

    private static void requireServerThread(ServerLevel level) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Region tickets must be managed on the server thread");
        }
    }
}
