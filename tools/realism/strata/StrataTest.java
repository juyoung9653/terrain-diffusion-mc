package com.github.xandergos.terraindiffusionmc.world.geology;

import java.util.Set;
import java.util.HashSet;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

public class StrataTest {
    public static void main(String[] args) {
        Set<Integer> hosts = new HashSet<>();
        int runs = 0, thickness = 0, minimum = 9999;
        for (int x = -1728; x <= 1728; x += 11) {
            int z = -x / 3 - 37;
            RockColumn original = new RockColumn(17, x, z, 1, 30, -64);
            assert original.base() >= 53 && original.host(original.base() - 1) == 0;
            int previous = original.host(62), start = 62;
            for (int y = 63; y < 315; y++) {
                int host = original.host(y);
                hosts.add(host);
                if (host != previous) {
                    if (start > 62) {
                        minimum = Math.min(minimum, y - start);
                        thickness += y - start;
                        runs++;
                    }
                    previous = host;
                    start = y;
                }
            }
            for (int scale : new int[]{2, 3, 6}) {
                // A scale-s sample at the same interval centre exposes the same unit.
                var enlarged = new RockColumn(17, x * scale, z * scale, scale, 30f / scale, -512);
                var last = new RockColumn(17, x * scale + scale - 1, z * scale + scale - 1, scale, 30f / scale, -64);
                for (int y = 63; y < 235; y++) {
                    assert enlarged.host(y) == last.host(y);
                    if (scale == 3) assert original.host(y) == enlarged.host(62 + 3 * (y - 62) + 1);
                }
            }
        }
        assert hosts.equals(Set.of(ROCK_STONE, ANDESITE, ROCK_TUFF, ROCK_GRANITE)) : hosts;
        assert runs > 1400 && minimum >= 7 && thickness / runs < 44 : runs + "/" + minimum;
        int attempts = 0;
        var model = GeologyModel.realistic(1357, -64, 1);
        // A single 84-block ore cell can contain only a deep vein. Cover many cells.
        for (int x = -640; x < 640; x += 13) for (int z = -640; z < 640; z += 13) {
            var beds = new RockColumn(1357, x, z, 1, 30, -64);
            var column = model.column(x, z, 146);
            for (int y = -56; y <= 146; y++) {
                int host = beds.host(y);
                if (host == 0) assert column.material(y, host) == column.material(y);
                if (y >= 146 - MIN_ROOF) {
                    assert column.cavity(y) == 0 && host != 0 && !isOre(host);
                } else if (host != 0) {
                    int material = column.material(y, host);
                    if (isOre(material)) {
                        assert acceptsHost(material, host);
                        attempts++;
                    } else assert material == host || material >= ICE;
                }
            }
        }
        assert attempts > 0;
        System.out.printf("PASS %d complete units, min %d, mean %.1f blocks, %d compatible ore grains%n",
                runs, minimum, (double) thickness / runs, attempts);
    }
}
