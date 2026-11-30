import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionDensityFunction;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import net.minecraft.world.level.levelgen.DensityFunction;

public final class TerrainDensityTest {
    private record Point(int blockX, int blockY, int blockZ) implements DensityFunction.FunctionContext {}

    public static void main(String[] args) {
        int[] ys = {-2032, -64, 63, 200, 735, 2031};
        for (int profile : new int[]{1, 2}) {
            var density = new TerrainDiffusionDensityFunction(profile);
            for (int scale = 1; scale <= 6; scale++) {
                WorldScaleManager.scale = scale;
                for (short meters : new short[]{Short.MIN_VALUE, -4000, -200, -1, 0, 10000, Short.MAX_VALUE}) {
                    LocalTerrainProvider.reset();
                    LocalTerrainProvider.put(-1, 0, meters);
                    double[] batch = new double[ys.length];
                    density.fillArray(batch, i -> new Point(-1, ys[i], 0));
                    for (int i = 0; i < ys.length; i++) {
                        double scalar = density.compute(new Point(-1, ys[i], 0));
                        double expected = HeightConverter.convertToMinecraftHeight(meters, scale, profile) - ys[i];
                        if (scalar != expected || batch[i] != scalar
                                || scalar < density.minValue() || scalar > density.maxValue()) {
                            throw new AssertionError("density contract at profile " + profile + ", scale " + scale
                                    + ", height " + meters + ", Y " + ys[i] + ": " + scalar + " / " + batch[i]);
                        }
                    }
                }
            }
            LocalTerrainProvider.reset();
            var missing = new Point(0, 200, 0);
            double[] batch = new double[1];
            density.fillArray(batch, i -> missing);
            if (batch[0] != 0.0 || density.compute(missing) != batch[0])
                throw new AssertionError("missing heightmap fallback");

            LocalTerrainProvider.put(-1, 0, (short) -200);
            LocalTerrainProvider.put(0, 0, (short) 500);
            Point[] path = {new Point(-1, 2, 0), new Point(-1, 3, 0), new Point(0, 16, 0),
                    new Point(7, -8, 10), new Point(-1, 8, 0)};
            double[] interleaved = new double[path.length];
            int[] calls = new int[path.length];
            density.fillArray(interleaved, i -> {
                calls[i]++;
                return path[i];
            });
            for (int i = 0; i < path.length; i++) {
                if (calls[i] != 1 || interleaved[i] != density.compute(path[i]))
                    throw new AssertionError("interleaved columns or context reads at index " + i);
            }
        }
        System.out.println("TerrainDensityTest: PASS (both profiles, six scales, scalar/bulk parity and bounds)");
    }
}
