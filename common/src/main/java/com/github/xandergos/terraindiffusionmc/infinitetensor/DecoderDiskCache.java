package com.github.xandergos.terraindiffusionmc.infinitetensor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** Bounded, disposable storage for published 256-square decoder windows. */
public final class DecoderDiskCache implements AutoCloseable {
    static final int SIDE = 256, VALUES = 2 * SIDE * SIDE;
    static final int HEADER_BYTES = 64, SLOT_BYTES = HEADER_BYTES + VALUES * Float.BYTES;
    private final FileChannel file;
    private final FileLock ownership;
    private final int slots;
    private final ThreadPoolExecutor writer;
    private final LongAdder hits = new LongAdder(), misses = new LongAdder(), writes = new LongAdder(),
            dropped = new LongAdder(), errors = new LongAdder();

    public DecoderDiskCache(Path path, long budget, boolean readOnly) throws IOException {
        slots = Math.toIntExact(budget / SLOT_BYTES);
        if (slots < 1) throw new IllegalArgumentException("Disk cache must fit a decoder window");
        if (!readOnly) Files.createDirectories(path.getParent());
        file = readOnly ? FileChannel.open(path, StandardOpenOption.READ)
                : FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            ownership = file.tryLock(0, Long.MAX_VALUE, readOnly);
            if (ownership == null) throw new IOException("Decoder cache in use");
            // The file contains only disposable decoder windows. Exclusive access permits a reduced budget.
            if (!readOnly && file.size() > budget) file.truncate((long) slots * SLOT_BYTES);
            writer = readOnly ? null : new ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(2), action -> {
                        Thread thread = new Thread(action, "terrain-decoder-cache-write");
                        thread.setDaemon(true);
                        return thread;
                    });
            if (writer != null) writer.allowCoreThreadTimeOut(true);
        } catch (IOException | RuntimeException | Error failure) {
            file.close();
            if (failure instanceof OverlappingFileLockException) throw new IOException("Decoder cache in use", failure);
            throw failure;
        }
    }

    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** Base-model outputs can depend on batch composition. Include the actual upstream slice. */
    public static byte[] key(byte[] namespace, int[] index, FloatTensor upstream) {
        MessageDigest hash = digest();
        hash.update(namespace);
        for (int coordinate : index) {
            hash.update((byte) (coordinate >>> 24)); hash.update((byte) (coordinate >>> 16));
            hash.update((byte) (coordinate >>> 8)); hash.update((byte) coordinate);
        }
        ByteBuffer floats = ByteBuffer.allocate(Float.BYTES * upstream.data.length).order(ByteOrder.LITTLE_ENDIAN);
        floats.asFloatBuffer().put(upstream.data);
        return hash.digest(floats.array());
    }

    private long offset(byte[] key) {
        return (long) Math.floorMod(ByteBuffer.wrap(key).getInt(), slots) * SLOT_BYTES;
    }

    public FloatTensor read(byte[] key) {
        long start = offset(key);
        try {
            byte[] header = new byte[HEADER_BYTES];
            if (readFully(ByteBuffer.wrap(header), start) && Arrays.equals(key, 0, 32, header, 0, 32)) {
                ByteBuffer raw = ByteBuffer.allocate(VALUES * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                if (readFully(raw, start + HEADER_BYTES)
                        && Arrays.equals(digest().digest(raw.array()), 0, 32, header, 32, HEADER_BYTES)) {
                    float[] values = new float[VALUES];
                    raw.flip().asFloatBuffer().get(values);
                    hits.increment();
                    return new FloatTensor(new int[]{2, SIDE, SIDE}, values);
                }
                errors.increment();
            }
        } catch (IOException ignored) { errors.increment(); }
        misses.increment();
        return null;
    }

    private boolean readFully(ByteBuffer buffer, long start) throws IOException {
        while (buffer.hasRemaining()) if (file.read(buffer, start + buffer.position()) <= 0) return false;
        return true;
    }

    private void writeFully(ByteBuffer buffer, long start) throws IOException {
        while (buffer.hasRemaining()) {
            if (file.write(buffer, start + buffer.position()) <= 0) throw new IOException("Incomplete decoder cache write");
        }
    }

    public void offer(byte[] key, FloatTensor tensor) {
        if (writer == null || tensor.data.length != VALUES) return;
        try {
            writer.execute(() -> {
                long start = offset(key);
                ByteBuffer raw = ByteBuffer.allocate(VALUES * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                raw.asFloatBuffer().put(tensor.data);
                ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES).put(key).put(digest().digest(raw.array())).flip();
                try {
                    writeFully(raw, start + HEADER_BYTES);
                    writeFully(header, start); // Checksum detects torn writes or races with a reader.
                    writes.increment();
                } catch (IOException ignored) { errors.increment(); }
            });
        } catch (RejectedExecutionException busy) { dropped.increment(); }
    }

    public String statistics() {
        return "hits=" + hits.sum() + " misses=" + misses.sum() + " writes=" + writes.sum()
                + " dropped=" + dropped.sum() + " errors=" + errors.sum();
    }

    @Override public void close() throws IOException {
        if (writer != null) {
            writer.shutdown();
            boolean interrupted = false;
            for (;;) {
                try { if (writer.awaitTermination(1, TimeUnit.SECONDS)) break; }
                catch (InterruptedException signal) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        try { ownership.close(); }
        finally { file.close(); }
    }
}
