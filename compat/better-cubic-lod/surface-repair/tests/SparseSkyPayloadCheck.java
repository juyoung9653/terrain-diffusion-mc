import dev.juyoung.cubicsurface.SparseSkyPayload;
import net.minecraft.world.level.chunk.DataLayer;

public final class SparseSkyPayloadCheck {
    public static void main(String[] args) {
        if (SparseSkyPayload.encode((x, z) -> 0).length != 0) throw new AssertionError("Dark layer encoding changed");
        check(new DataLayer(SparseSkyPayload.encode((x, z) -> 15)), false);
        check(new DataLayer(SparseSkyPayload.encode(SparseSkyPayloadCheck::withShade)), true);
        System.out.println("SparseSkyPayloadCheck PASS (direct sky, shade, mixed columns, dark layer)");
    }

    private static int withShade(int x, int z) {
        return (x * 3 + z * 9) & 15;
    }

    private static void check(DataLayer layer, boolean mixed) {
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int expected = mixed ? withShade(x, z) : 15;
                    int actual = layer.get(x, y, z);
                    if (actual != expected) throw new AssertionError("Incorrect skylight at " + x + ", " + y + ", " + z);
                }
            }
        }
    }
}
