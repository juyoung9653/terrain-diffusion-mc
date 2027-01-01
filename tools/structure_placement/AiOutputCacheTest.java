import com.github.xandergos.terraindiffusionmc.diagnostic.AiOutputCache;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;

public class AiOutputCacheTest {
    static byte[] key(String model, String runtime, float noise, long... shape) {
        return AiOutputCache.key(model, runtime, new Object[][]{
                {"x", new float[]{noise, 1}, shape}, {"noise_labels", new float[]{0.5f}, new long[]{1}}});
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError(AiOutputCache.report());
    }

    public static void main(String[] args) throws Exception {
        check(AiOutputCache.runtime("unknown", "v1") == null);
        check(!AiOutputCache.runtime("CPU", "v1").equals(AiOutputCache.runtime("CPU", "v2")));
        byte[] key = key("model", "cuda", 0f, 1, 2);
        float[] expected = {Float.intBitsToFloat(0x7fc01234), -0f, 1.5f, Float.POSITIVE_INFINITY};
        if (args[0].equals("cold")) {
            check(AiOutputCache.read(key) == null);
            AiOutputCache.write(key, expected);
            check(AiOutputCache.report().get("writes") == 1);
            return;
        }
        float[] actual = AiOutputCache.read(key);
        check(actual != null && actual.length == expected.length);
        for (int i = 0; i < actual.length; i++)
            check(Float.floatToRawIntBits(actual[i]) == Float.floatToRawIntBits(expected[i]));
        actual[1] = 42;
        check(AiOutputCache.read(key)[1] == 0);
        for (byte[] other : new byte[][]{key("new-model", "cuda", 0f, 1, 2),
                key("model", "cpu", 0f, 1, 2), key("model", "cuda", -0f, 1, 2),
                key("model", "cuda", 0f, 2, 1)}) {
            check(!Arrays.equals(key, other) && AiOutputCache.read(other) == null);
        }
        Path file = Path.of(System.getProperty("td.aiCacheDir"), HexFormat.of().formatHex(key) + ".bin");
        byte[] altered = Files.readAllBytes(file);
        altered[altered.length - 1] ^= 1;
        for (byte[] bad : new byte[][]{altered, new byte[2]}) {
            Files.write(file, bad);
            check(AiOutputCache.read(key) == null);
            AiOutputCache.write(key, expected);
            check(Arrays.equals(AiOutputCache.read(key), expected));
        }
        check(AiOutputCache.report().get("corrupt") == 2);
    }
}
