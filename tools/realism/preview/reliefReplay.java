import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;
import com.github.xandergos.terraindiffusionmc.world.HeightConverter;
import java.io.*;

/** Binary bridge for relief.py. No game, model or chunk readers on the class path. */
final class ReliefReplay {
    private static float[] plane(DataInputStream input, int n) throws IOException {
        float[] result = new float[n];
        for (int i = 0; i < n; i++) result[i] = input.readFloat();
        return result;
    }

    private static int ground(float metres) throws IOException {
        if (!Float.isFinite(metres)) throw new IOException("non-finite terrain");
        // Same integer conversion as LocalTerrainProvider.buildHeightmapData.
        short stored = (short) Math.clamp((int) Math.floor(metres), -32768, 32767);
        return HeightConverter.convertToMinecraftHeight(stored, 1) - 1;
    }

    public static void main(String[] args) throws IOException {
        var in = new DataInputStream(new BufferedInputStream(System.in));
        var out = new DataOutputStream(new BufferedOutputStream(System.out));
        long seed = in.readLong();
        int halo = in.readInt();
        int profile = in.readInt();
        if (profile < 3 || profile > 5) throw new IOException("unsupported terrain profile");
        if (halo != RealisticTerrain.HALO) throw new IOException("capture halo differs from terrain kernel");
        var settings = new RealisticTerrain.Settings(in.readFloat(), in.readFloat(), in.readFloat(),
                in.readFloat(), in.readFloat(), in.readFloat());
        if (settings.equals(RealisticTerrain.Settings.DEFAULT)) settings = RealisticTerrain.Settings.DEFAULT;
        for (int tiles = in.readInt(); tiles > 0; tiles--) {
            int x = in.readInt(), z = in.readInt(), w = in.readInt(), h = in.readInt();
            int n = (w + 2 * halo) * (h + 2 * halo);
            var input = new RealisticTerrain.Input(seed, x, z, w, h, 30,
                    plane(in, n), plane(in, n), plane(in, n), profile >= 4, profile == 5);
            float[] raw = input.original();
            long start = System.nanoTime();
            float[] current = input.apply(settings);
            out.writeLong(System.nanoTime() - start);
            // Read the archived result only after the independent computation.
            for (int i = 0; i < current.length; i++) {
                float baseline = in.readFloat();
                out.writeFloat(current[i]);
                out.writeFloat(baseline);
                out.writeShort(ground(raw[i]));
                out.writeShort(ground(baseline));
                out.writeShort(ground(current[i]));
            }
        }
        if (in.read() != -1) throw new IOException("extra input data");
        out.flush();
    }
}
