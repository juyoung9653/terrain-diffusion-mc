package com.github.xandergos.terraindiffusionmc.pipeline;

import ai.onnxruntime.OrtSession;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One CUDA graph, one session and one owning thread. All submissions are made
 * while holding GPU_SLOT_LOCK or before the new model has been published.
 * The worker never calls back into OnnxModel.run(), close() or that lock.
 */
final class CompactDecoder {
    static final String SHA256 = "af32fdd6955f15611c5fe4696f5a6c96dd008657b361f391db1c948739d125ee";
    static final int N = 256 * 256, LATENTS = 4 * 32 * 32;
    private final FloatBuffer packed = direct(LATENTS + 1 + N), output = direct(N);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "terrain-diffusion-decoder-graph");
        thread.setDaemon(true);
        return thread;
    });
    private Thread owner;
    private long handle;
    private long calls;
    private static native long open(long session);
    private static native long infer(long handle, long input, long output, long debug);
    private static native long release(long handle);

    private static long address(FloatBuffer b) {
        return Pointer.nativeValue(Native.getDirectBufferPointer(b));
    }

    private static FloatBuffer direct(int n) {
        return ByteBuffer.allocateDirect(n * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    <T> T call(Callable<T> action) {
        var pending = worker.submit(action);
        // A cancelled caller must not retire or reuse graph memory during inference.
        boolean interrupted = false;
        try {
            for (;;) {
                try { return pending.get(); }
                catch (InterruptedException e) { interrupted = true; }
                catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof Error fatal) throw fatal;
                    if (cause instanceof RuntimeException failure) throw failure;
                    throw new IllegalStateException("Decoder graph worker failed", cause);
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    void bind(OrtSession session) throws ReflectiveOperationException {
        if (!session.getInputNames().equals(Set.of("x","noise_labels")) || session.getNumOutputs() != 1)
            throw new IllegalStateException("Unsupported decoder interface");
        // ORT Java 1.20.0 does not expose CUDA device buffers. Borrow the session
        // only while holding its owner alive. The native adapter also checks ORT.
        var field = OrtSession.class.getDeclaredField("nativeHandle");
        if (!field.trySetAccessible()) throw new IllegalStateException("Cannot access ORT session");
        long pointer = field.getLong(session);
        if (pointer == 0) throw new IllegalStateException("Empty ORT session");
        owner = Thread.currentThread();
        handle = open(pointer);
        if (handle <= 0) throw new IllegalStateException("CUDA graph binding failed " + handle);
    }

    // Accept only exact nearest-neighbour replication, including the sign of zero.
    static boolean pack(FloatBuffer dst, float[] image, float label) {
        if (image.length != N * 5) return false;
        int index = 0;
        for (int c = 1; c < 5; c++) {
            for (int z = 0; z < 256; z += 8) {
                for (int x = 0; x < 256; x += 8) {
                    int start = c * N + z * 256 + x;
                    float value = image[start];
                    int bits = Float.floatToRawIntBits(value);
                    for (int row = start; row < start + 2048; row += 256)
                        for (int i = row; i < row + 8; i++)
                            if (Float.floatToRawIntBits(image[i]) != bits) return false;
                    dst.put(index++, value);
                }
            }
        }
        dst.put(LATENTS, label);
        dst.put(LATENTS + 1, image, 0, N);
        return true;
    }

    float[] run(float[] image, float label) {
        if (Thread.currentThread() != owner || handle <= 0) throw new IllegalStateException("Invalid CUDA graph owner");
        if (!pack(packed, image, label)) throw new IllegalArgumentException("Unsupported decoder input layout");
        return inferPacked();
    }

    // The pipeline already holds the exact 32x32 latent samples. Keep them compact all the way to CUDA.
    static void packPlanes(FloatBuffer dst, float[] noise, float[] latents, float label) {
        if (noise.length != N || latents.length != LATENTS) throw new IllegalArgumentException("Decoder plane size");
        dst.put(0, latents);
        dst.put(LATENTS, label);
        dst.put(LATENTS + 1, noise);
    }

    float[] runPlanes(float[] noise, float[] latents, float label) {
        if (Thread.currentThread() != owner || handle <= 0) throw new IllegalStateException("Invalid CUDA graph owner");
        packPlanes(packed, noise, latents, label);
        return inferPacked();
    }

    private float[] inferPacked() {
        long status = infer(handle, address(packed), address(output), 0);
        if (status != 0) throw new IllegalStateException("CUDA graph inference failed " + status);
        float[] result = new float[N];
        output.get(0, result);
        for (float value : result)
            if (!Float.isFinite(value)) throw new IllegalStateException("Nonfinite CUDA graph output");
        calls++;
        return result;
    }

    long calls() { return calls; }

    void unbind() {
        if (handle > 0) release(handle);
        handle = 0;
    }

    void shutdown() {
        worker.shutdown();
    }
}
