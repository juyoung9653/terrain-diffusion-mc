import com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel;
import com.github.xandergos.terraindiffusionmc.world.geology.SpringOutlet;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

import java.util.HashSet;
import java.util.Set;

import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

/** Actual underground graph, temperature, recharge and mineral rules. No Minecraft runtime. */
public final class GeologyTest {
    private static final long SEED = 91_357L;

    public static void main(String[] args) {
        assert !SpringOutlet.suppress(81, 73, 73);
        assert SpringOutlet.suppress(82, 73, 73);
        assert !SpringOutlet.suppress(82, 68, 69) : "water landing";
        assert !SpringOutlet.suppress(42, 100, 100) : "cave roof";
        assert acceptsHost(ORE_ZINC, LIMESTONE) && acceptsHost(ORE_ZINC, ASURINE);
        assert !acceptsHost(ORE_ZINC, BASALT) && !acceptsHost(ORE_ZINC, ROCK_SANDSTONE);
        assert acceptsHost(ORE_COPPER, VERIDIUM) && acceptsHost(ORE_IRON, CRIMSITE);
        assert acceptsHost(ORE_GOLD, OCHRUM) && !acceptsHost(ORE_DIAMOND, DRIPSTONE);
        compareConduits();
        verifyFloor(-64, 2);
        verifyFloor(-736, 2);
        verifyFloor(-1968, 6);
    }

    private static void compareConduits() {
        GeologyModel[] models = {new GeologyModel(SEED, -400, 1, 2), GeologyModel.realistic(SEED, -400, 1)};
        int[] blocks = new int[2], passages = new int[2], tall = new int[2];
        for (int x = -896; x < 896; x += 12) for (int z = -896; z < 896; z += 12) {
            for (int i = 0; i < 2; i++) {
                var column = models[i].column(x, z, 120);
                int height = 0;
                for (int y = -390; y < 100; y++) {
                    if (column.cavity(y) != 0) {
                        blocks[i]++;
                        if (++height == 1) passages[i]++;
                        if (height == 15) tall[i]++;
                    } else height = 0;
                }
            }
        }
        System.out.printf("V2 -> natural, runs %d -> %d, mean height %.2f -> %.2f, >=15 blocks %d -> %d%n",
                passages[0], passages[1], (double) blocks[0] / passages[0], (double) blocks[1] / passages[1],
                tall[0], tall[1]);
        assert passages[1] > passages[0] : "lost branches";
        assert (long) blocks[1] * passages[0] < (long) blocks[0] * passages[1] : "tunnels not thinner";
        assert tall[1] > 0 && tall[1] < tall[0] : "expected fewer tall voids";
    }

    private static void verifyFloor(int floor, int scale) {
        var model = GeologyModel.realistic(SEED, floor, scale);
        Set<Integer> rocks = new HashSet<>(), skins = new HashSet<>(), ores = new HashSet<>();
        int air = 0, water = 0, lakes = 0;
        int spacing = floor == -64 ? 1 : scale;
        int roof = 63 + 65 * spacing;
        long snapshot = fingerprint(model, roof, floor);
        for (int gx = -2100; gx <= 2100; gx += 28) for (int gz = -2100; gz <= 2100; gz += 28) {
            int x = gx * spacing, z = gz * spacing;
            float wet = RealisticTerrain.waterTableDepthMeters(SEED, gx, gz, 600, .04f, 14, 1900);
            float dry = RealisticTerrain.waterTableDepthMeters(SEED, gx, gz, 600, .58f, 14, 130);
            var humid = model.column(x, z, roof, 14, wet);
            var arid = model.column(x, z, roof, 14, dry);
            var frozen = model.column(x, z, roof, -12, dry);
            assert humid.waterY() > arid.waterY() : "recharge did not raise groundwater";
            assert humid.cavity(floor + 8) == 0 && humid.cavity(roof - MIN_ROOF) == 0;
            if (humid.cavity(humid.waterY()) == 2 && humid.cavity(humid.waterY() + 1) == 1) lakes++;
            for (int y = floor + 6; y < roof - MIN_ROOF; y++) {
                int state = humid.cavity(y);
                if (state == 1) air++;
                if (state == 2) water++;
                assert (state != 0) == (arid.cavity(y) != 0);
                assert state != 2 || y <= humid.waterY();
                assert state != 1 || y > humid.waterY();
                if (state != 0) continue;
                rocks.add(humid.rock(y));
                int material = humid.material(y);
                if (isOre(material)) {
                    assert acceptsHost(material, humid.rock(y)) : "incompatible ore host";
                    ores.add(material);
                }
                if (humid.cavity(y - 1) == 0 && humid.cavity(y + 1) == 0) {
                    assert humid.lining(y) == 0;
                    continue;
                }
                skins.add(humid.lining(y));
                skins.add(arid.lining(y));
                skins.add(frozen.lining(y));
            }
        }
        skins.remove(0);
        System.out.printf("floor=%d rocks=%d skins=%s ores=%s air=%d water=%d lakeColumns=%d%n",
                floor, rocks.size(), skins, ores, air, water, lakes);
        assert rocks.size() == 19 && skins.size() == 5 && ores.size() == 7;
        assert air > 0 && water > 0 && lakes > 0;
        assert snapshot == fingerprint(model, roof, floor) : "order or tile eviction changed output";
        assert snapshot != fingerprint(GeologyModel.realistic(SEED + 1, floor, scale), roof, floor);
    }

    private static long fingerprint(GeologyModel model, int roof, int floor) {
        long hash = 17;
        for (int x : new int[]{-673, -672, -225, -224, -113, -112, -17, -16, -1, 0, 1, 15, 16}) {
            var column = model.column(x, -x - 19, roof);
            for (int y = floor + 6; y < roof - MIN_ROOF; y++)
                hash = hash * 31 + column.material(y) * 3 + column.cavity(y);
        }
        return hash;
    }
}
