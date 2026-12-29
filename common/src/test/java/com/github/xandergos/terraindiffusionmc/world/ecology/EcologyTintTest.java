package com.github.xandergos.terraindiffusionmc.world.ecology;

/** Surface biome counts from the dry woodland / grassland / woodland crossing at Z=-888. */
public final class EcologyTintTest {
    public static void main(String[] args) {
        EcologyTint[] row = {
                sample(16, 0, 0), sample(7, 9, 0), sample(0, 13, 3), sample(0, 1, 15), sample(0, 0, 16)
        };
        for (boolean leaves : new boolean[] { false, true }) {
            int dry = leaves ? 0x81933E : 0xA6AC50;
            int grassland = leaves ? 0x7C9842 : 0x98AD55;
            int mild = leaves ? 0x779C47 : 0x90AD59;
            int previous = dry;
            for (int x = 648; x < 712; x++) {
                int local = x < 664 ? dry : x < 684 ? grassland : mild;
                int i = (x - 648) >> 4;
                int color = EcologyTint.blend(x, -888, leaves, local, row[i], row[i + 1], null, null);
                for (int shift = 0; shift <= 16; shift += 8) {
                    int delta = ((color >> shift) & 255) - ((previous >> shift) & 255);
                    require(shift == 16 ? delta >= -1 && delta <= 0 : delta >= 0 && delta <= 1,
                            "abrupt or reversed gradient at " + x);
                }
                previous = color;
            }
            require(previous == mild, "woodland interior");
        }
        require(sample(0, 0, 0) == null, "no land");
        int local = 0x123456;
        require(EcologyTint.blend(-12, -3, false, local, null, null, null, null) == local, "unloaded");
        EcologyTint white = new EcologyTint(0xFFFFFF, 0, 16);
        EcologyTint black = new EcologyTint(0, 0xFFFFFF, 16);
        require(EcologyTint.blend(-8, 0, false, 0, white, null, black, null) == 0x808080, "north/south");
        require(EcologyTint.blend(-16, -16, true, 0, white, black, black, white) == 0x808080, "four neighbours");
        require(EcologyTint.blend(8, 8, false, 0, new EcologyTint(0xFFFFFF, 0, 1), null, null, null)
                == 0x101010, "one land sample must not tint a whole coast");
        require(EcologyTint.blend(16, 8, false, 0, white, null, null, null) == 0x808080, "missing neighbour");
        System.out.println("EcologyTintTest passed");
    }

    private static EcologyTint sample(int dry, int grassland, int mild) {
        EcologyTint.Builder b = new EcologyTint.Builder();
        for (int i = 0; i < dry; i++) b.add(0xA6AC50, 0x81933E);
        for (int i = 0; i < grassland; i++) b.add(0x98AD55, 0x7C9842);
        for (int i = 0; i < mild; i++) b.add(0x90AD59, 0x779C47);
        return b.finish();
    }

    private static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
