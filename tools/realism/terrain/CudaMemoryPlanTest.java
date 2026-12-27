package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.Arrays;

public final class CudaMemoryPlanTest {
    public static void main(String[] args) {
        var plan = CudaMemoryPlan.calculate(0, false, 16303, 15099);
        assert plan.budgetMiB() == 9781 && !plan.offload();
        assert plan.coarseMiB() + plan.baseMiB() + plan.decoderMiB() == plan.budgetMiB();
        assert plan.baseMiB() > plan.decoderMiB() && plan.decoderMiB() > plan.coarseMiB();
        var low = CudaMemoryPlan.calculate(0, false, 6144, 3440);
        assert low.offload() && low.baseMiB() == 2672 && low.coarseMiB() == low.decoderMiB();
        var manual = CudaMemoryPlan.calculate(3800, false, 0, 0);
        assert manual.offload() && manual.decoderMiB() == 3800;
        var disabled = CudaMemoryPlan.calculate(-1, false, 0, 0);
        assert !disabled.offload() && disabled.baseMiB() == 0;
        var unknown = CudaMemoryPlan.calculate(0, false, 0, 0);
        assert !unknown.offload() && unknown.budgetMiB() == 4096;
        String single = "0, GPU-111, 8192, 6920";
        String dual = single + "\n1, GPU-222, 16384, 13000\n";
        assert Arrays.equals(CudaMemoryPlan.parse(single, null), new int[]{8192, 6920});
        assert Arrays.equals(CudaMemoryPlan.parse(dual, "1,0"), new int[]{16384, 13000});
        assert Arrays.equals(CudaMemoryPlan.parse(dual, "GPU-22"), new int[]{16384, 13000});
        assert CudaMemoryPlan.parse(dual, null)[0] == 0;
        assert CudaMemoryPlan.parse(dual, "GPU-")[0] == 0;
        assert CudaMemoryPlan.parse("0, GPU-111, 3, 5", "")[0] == 0;
        assert CudaMemoryPlan.parse("0, GPU-111, N/A, 2", "")[0] == 0;
        System.out.println("CUDA arena policy OK " + CudaMemoryPlan.select(false, false, 0));
    }
}
