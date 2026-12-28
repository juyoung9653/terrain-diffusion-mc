package com.github.xandergos.terraindiffusionmc.world.geology;

import com.github.xandergos.terraindiffusionmc.pipeline.RegionalStrata;
import java.util.HashSet;
import java.util.Set;
import static com.github.xandergos.terraindiffusionmc.world.geology.GeologyModel.*;

public class RegionalStrataTest {
    public static void main(String[] args) {
        int columns = 0, massive = 0, varied = 0, narrow = 0, wide = 0, contacts = 0, lateral = 0, ore = 0;
        Set<Integer> hosts = new HashSet<>();
        for (long seed : new long[]{1357, 8984794872968810960L}) {
            var geology = GeologyModel.realistic(seed, -64, 1);
            // Cross both sides of negative and positive chunk boundaries.
            for (int x = -2304; x <= 2304; x += 48) for (int z = -2048; z <= 2048; z += 173) {
                var field = RegionalStrata.at(seed, x, z);
                var beds = new RockColumn(seed, x, z, 1, 30, -64, true);
                var neighbour = new RockColumn(seed, x - 1, z, 1, 30, -64, true);
                var enlarged = new RockColumn(seed, 3 * x + 2, 3 * z + 1, 3, 10, -512, true);
                assert beds.base() >= 53 && beds.host(beds.base() - 1) == 0;
                var column = geology.column(x, z, 172, 8, 20, beds::host);
                int first = 62, changes = 0;
                for (int y = 62; y < 172; y++) {
                    int host = beds.host(y);
                    hosts.add(host);
                    assert column.rock(y) == host && enlarged.host(62 + 3 * (y - 62) + 1) == host;
                    float h = (y - 62 + .5f) * 30;
                    float strength = field.strength(h);
                    assert strength == beds.regionalStrength(y) && strength >= 0 && strength <= 1;
                    assert Math.abs(field.relief(h)) <= .20f;
                    assert host == switch (field.rock(h)) {
                        case TUFF -> ROCK_TUFF;
                        case STONE -> ROCK_STONE;
                        case ANDESITE -> ANDESITE;
                        case GRANITE -> ROCK_GRANITE;
                    };
                    if (host != neighbour.host(y)) lateral++;
                    if (y > 62 && host != beds.host(y - 1)) {
                        if (changes > 0 && y - first <= 4) narrow++;
                        if (changes > 0 && y - first >= 20) wide++;
                        first = y;
                        changes++;
                        contacts++;
                    }
                    if (y >= 172 - MIN_ROOF) assert column.cavity(y) == 0;
                    else if (isOre(column.material(y))) {
                        assert acceptsHost(column.material(y), host);
                        ore++;
                    }
                }
                if (changes == 0) massive++;
                if (changes >= 6) varied++;
                columns++;
            }
        }
        assert hosts.equals(Set.of(ROCK_STONE, ANDESITE, ROCK_TUFF, ROCK_GRANITE));
        assert massive > columns / 20 && varied > columns / 10;
        assert wide > columns / 10 && narrow > columns / 10 && ore > 0;
        // Contacts must dip, but changes across chunk edges should be much
        // less common than vertical transitions between successive beds.
        assert lateral > 0 && lateral * 2 < contacts : lateral + "/" + contacts;
        System.out.printf("PASS %d columns, %d massive, %d layered, %d contacts, %d lateral changes, %d ore grains%n",
                columns, massive, varied, contacts, lateral, ore);
    }
}
