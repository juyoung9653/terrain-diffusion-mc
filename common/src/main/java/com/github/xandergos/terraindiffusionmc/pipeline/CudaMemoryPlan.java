package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * One budget for the three ONNX CUDA arenas belonging to a pipeline. Driver contexts,
 * libraries and the renderer have separate allocations. Values here are binary MiB.
 */
public record CudaMemoryPlan(int totalMiB, int freeMiB, int budgetMiB, boolean offload,
                             int coarseMiB, int baseMiB, int decoderMiB) {
    private static final int MIN_RESIDENT = 4096;

    static CudaMemoryPlan select(boolean cpu, boolean offload, int configured) {
        if (cpu) return calculate(-1, offload, 0, 0);
        int requested = Integer.getInteger("td.inference.gpuMemoryMiB", configured);
        int oldLimit = Integer.getInteger("td.inference.cudaArenaMiB", 0);
        if (requested == 0 && oldLimit > 0) {
            // Respect the original explicit per-session override.
            return new CudaMemoryPlan(0, 0, Math.multiplyExact(oldLimit, offload ? 1 : 3),
                    offload, oldLimit, oldLimit, oldLimit);
        }
        int[] memory = requested == 0 ? detect() : new int[2];
        return calculate(requested, offload, memory[0], memory[1]);
    }

    static CudaMemoryPlan calculate(int requested, boolean offload, int total, int free) {
        if (requested < -1) throw new IllegalArgumentException("inference.gpu_memory_mib must be -1, 0 or positive");
        int budget = requested;
        if (requested == 0) {
            // Keep space for the game, compositor, shaders and other open applications.
            // The stage model itself needs roughly 2 GiB on this model family.
            budget = total > 0 ? Math.min(total, Math.max(2560, Math.min(
                    (int) (total * 3L / 5), Math.max(0, free - 768)))) : MIN_RESIDENT;
        }
        if (budget == -1) return new CudaMemoryPlan(total, free, 0, offload, 0, 0, 0);
        // Offloaded stages never overlap. Repurpose all of the budget when changing stages.
        if (offload || budget < MIN_RESIDENT)
            return new CudaMemoryPlan(total, free, budget, true, budget, budget, budget);
        int coarse = Math.min(768, budget / 10);
        int decoder = (budget - coarse) / 3;
        return new CudaMemoryPlan(total, free, budget, false, coarse, budget - coarse - decoder, decoder);
    }

    /** Only a single unambiguous visible GPU can be matched to CUDA device zero. */
    static int[] parse(String text, String visible) {
        String[] rows = text.strip().split("\\R");
        String wanted = visible == null ? "" : visible.split(",", -1)[0].strip();
        if (wanted.isEmpty() && rows.length != 1) return new int[2];
        int[] result = null;
        for (String row : rows) {
            String[] s = row.strip().split("\\s*,\\s*");
            if (s.length != 4) return new int[2];
            if (!wanted.isEmpty() && !wanted.equals(s[0]) && !(wanted.startsWith("GPU-") && s[1].startsWith(wanted)))
                continue;
            if (result != null) return new int[2];
            try {
                int total = Integer.parseInt(s[2]), free = Integer.parseInt(s[3]);
                if (total < 1 || free < 0 || free > total) return new int[2];
                result = new int[]{total, free};
            } catch (NumberFormatException invalid) {
                return new int[2];
            }
        }
        return result == null ? new int[2] : result;
    }

    private static int[] detect() {
        Process child = null;
        try {
            child = new ProcessBuilder("nvidia-smi", "--query-gpu=index,uuid,memory.total,memory.free",
                    "--format=csv,noheader,nounits").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (child.waitFor(1500, TimeUnit.MILLISECONDS) && child.exitValue() == 0)
                return parse(new String(child.getInputStream().readNBytes(16384), StandardCharsets.US_ASCII),
                        System.getenv("CUDA_VISIBLE_DEVICES"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | SecurityException ignored) {
            // No driver utility on some dedicated servers and CPU-only installations.
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
        }
        return new int[2];
    }
}
