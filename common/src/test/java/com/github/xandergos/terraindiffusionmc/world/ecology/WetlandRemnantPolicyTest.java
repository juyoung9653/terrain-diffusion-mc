package com.github.xandergos.terraindiffusionmc.world.ecology;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.github.xandergos.terraindiffusionmc.world.ecology.WetlandRemnantPolicy.Cell;

/** JDK-only checks of the owner-chunk policy, including the December 24 wetland seam. */
public final class WetlandRemnantPolicyTest {
    private record P(int x, int y, int z) {}

    private static final class Grid implements WetlandRemnantPolicy.Grid {
        final Map<P, Cell> cells = new HashMap<>();
        final Set<P> structures = new HashSet<>();
        final Set<P> mud = new HashSet<>();
        final Set<P> wetSlabs = new HashSet<>();
        final Set<P> cleared = new HashSet<>();
        int ownerX, ownerZ;
        boolean river = true, bank;
        int level = 66, neighbour = 66, drop = 3;

        private boolean owned(int x, int z) {
            return (x >> 4) == ownerX && (z >> 4) == ownerZ;
        }
        public int waterLevel(int x, int z) { return owned(x, z) ? level : neighbour; }
        public Cell cell(int x, int y, int z) {
            require(owned(x, z), "read of neighbour");
            return cells.getOrDefault(new P(x, y, z), Cell.AIR);
        }
        public boolean lowerRiver(int x, int y, int z, int maxDrop) { return river && drop <= maxDrop; }
        public boolean mud(int x, int y, int z) {
            return cell(x, y, z) == Cell.SOLID && mud.contains(new P(x, y, z));
        }
        public boolean generatedWetMudSlab(int x, int y, int z) {
            return cell(x, y, z) == Cell.SOLID && wetSlabs.contains(new P(x, y, z));
        }
        public void drainSlab(int x, int y, int z) {
            require(owned(x, z) && wetSlabs.remove(new P(x, y, z)), "invalid slab drain");
        }
        Grid mudAt(int x, int y, int z) {
            mud.add(new P(x, y, z));
            return put(x, y, z, Cell.SOLID);
        }
        public boolean lowerBank(int x, int y, int z) { return bank; }
        public boolean protectedAt(int x, int y, int z) { return structures.contains(new P(x, y, z)); }
        public boolean clear(int x, int y, int z) {
            P p = new P(x, y, z);
            require(owned(x, z) && !structures.contains(p) && cells.remove(p) != null, "unsafe write " + p);
            return cleared.add(p);
        }
        boolean cleanAt(int x, int z) {
            ownerX = x >> 4;
            ownerZ = z >> 4;
            return WetlandRemnantPolicy.clean(this, ownerX << 4, ownerZ << 4, 63);
        }
        Grid put(int x, int y, int z, Cell state) {
            cells.put(new P(x, y, z), state);
            return this;
        }
    }

    private static void require(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }

    private static Grid caps(int count, Cell kind) {
        Grid g = new Grid();
        for (int x = 2; x < count + 2; x++) g.put(x, 65, 3, kind);
        return g;
    }

    private static Grid ledge(int x, int z, int caps) {
        Grid g = new Grid().put(x, 67, z, Cell.SOURCE).mudAt(x, 66, z).mudAt(x, 65, z);
        g.level = g.neighbour = 68;
        int[][] sides = {{1, 0}, {0, -1}, {-1, 0}, {0, 1}};
        for (int i = 0; i < sides.length; i++) {
            int sx = x + sides[i][0], sz = z + sides[i][1];
            g.mudAt(sx, 65, sz);
            if (i < caps) g.put(sx, 67, sz, Cell.SOIL);
            else g.mudAt(sx, 66, sz).put(sx, 67, sz, Cell.PLANT);
        }
        return g;
    }

    private static void keepSource(Grid g, String message) {
        g.cleanAt(5, 5);
        require(g.cell(5, 67, 5) == Cell.SOURCE, message);
    }

    private static void mudLedges() {
        for (int x : new int[]{-605, -600}) {
            int count = x == -605 ? 2 : 4;
            Grid g = ledge(x, -650, count);
            require(g.cleanAt(x, -650) && g.cleared.size() == count + 1
                    && g.cell(x, 67, -650) == Cell.AIR && g.mud(x, 66, -650), "exposed wetland source");
            require(!g.cleanAt(x, -650), "ledge idempotence");
        }
        keepSource(ledge(5, 5, 0), "intact wetland");
        keepSource(ledge(5, 5, 1), "single outlet");
        Grid spring = ledge(5, 5, 2);
        spring.cells.remove(new P(6, 67, 5));
        spring.cells.remove(new P(5, 67, 4));
        keepSource(spring, "natural spring without carved caps");
        keepSource(ledge(5, 5, 2).put(5, 68, 5, Cell.FALLING), "feeds from above");
        keepSource(ledge(5, 5, 2).put(4, 68, 5, Cell.FLOW), "feeds from higher bank");
        keepSource(ledge(5, 5, 2).put(4, 67, 5, Cell.FLOW), "existing flow");
        keepSource(ledge(5, 5, 2).put(4, 67, 5, Cell.SOURCE), "pond");
        keepSource(ledge(5, 5, 2).put(4, 67, 5, Cell.SOLID), "bank or waterlogged block");
        keepSource(ledge(5, 5, 2).put(4, 67, 5, Cell.SOLID).put(5, 67, 6, Cell.SOLID),
                "vegetated connection to wetland");
        keepSource(ledge(5, 5, 2).put(6, 65, 5, Cell.AIR), "large drop");
        Grid rock = ledge(5, 5, 2);
        rock.mud.remove(new P(5, 66, 5));
        keepSource(rock, "non-mud support");
        Grid tall = ledge(5, 5, 2);
        tall.drop = 5;
        keepSource(tall, "deep river valley");
        Grid protectedSource = ledge(5, 5, 2);
        protectedSource.structures.add(new P(5, 67, 5));
        keepSource(protectedSource, "structure");
        Grid boundary = ledge(0, 5, 2);
        boundary.cleanAt(0, 5);
        require(boundary.cell(0, 67, 5) == Cell.SOURCE, "unknown seam");
        Grid bankSpring = new Grid().put(-767, 65, -417, Cell.SOURCE).put(-767, 64, -417, Cell.FALLING)
                .put(-768, 65, -417, Cell.SOIL).put(-768, 64, -417, Cell.SOIL)
                .put(-768, 66, -417, Cell.PLANT).put(-766, 65, -417, Cell.FLOW);
        require(!bankSpring.cleanAt(-767, -417), "one-sided bank outlet at chunk boundary");
        Grid slab = ledge(5, 5, 2);
        slab.mud.remove(new P(5, 66, 5));
        slab.put(4, 67, 5, Cell.SOLID).put(5, 67, 6, Cell.SOIL).put(5, 68, 6, Cell.CANE);
        keepSource(slab, "waterlogged slab beneath a reed bank");
        Grid isolated = artificialSlab();
        require(isolated.cleanAt(5, 5) && isolated.cell(5, 67, 5) == Cell.AIR
                && isolated.cell(5, 66, 5) == Cell.SOLID && isolated.wetSlabs.isEmpty(), "keep dry slab shape");
        Grid connected = artificialSlab().put(5, 66, 6, Cell.SOURCE);
        keepSource(connected, "slab connected to water below");
        require(connected.wetSlabs.size() == 1, "connected slab remains waterlogged");
        Grid sheltered = artificialSlab();
        sheltered.structures.add(new P(5, 66, 5));
        keepSource(sheltered, "structure slab");
        require(sheltered.wetSlabs.size() == 1, "structure slab remains waterlogged");
        keepSource(artificialSlab().put(5, 65, 5, Cell.AIR), "unsupported slab");
        keepSource(artificialSlab().put(5, 67, 6, Cell.SOURCE), "connected source on generated slab");
    }

    private static Grid artificialSlab() {
        Grid g = ledge(5, 5, 2).put(6, 66, 5, Cell.PLANT).put(5, 66, 4, Cell.PLANT);
        P p = new P(5, 66, 5);
        g.mud.remove(p);
        g.wetSlabs.add(p);
        return g;
    }

    public static void main(String[] args) {
        mudLedges();
        Grid seam = new Grid().put(-737, 65, -414, Cell.SOURCE)
                .put(-737, 64, -414, Cell.PLANT).put(-737, 63, -414, Cell.PLANT)
                .put(-737, 62, -414, Cell.SOLID);
        seam.neighbour = 0;
        require(!seam.cleanAt(-737, -414), "dry cliff edge");
        seam.neighbour = 66;
        require(seam.cleanAt(-737, -414) && seam.cleared.equals(Set.of(new P(-737, 65, -414))), "fountain");
        require(!seam.cleanAt(-737, -414), "idempotence");
        Grid pair = caps(2, Cell.SOURCE).put(2, 64, 3, Cell.FALLING).put(3, 64, 3, Cell.FALLING);
        require(pair.cleanAt(2, 3) && pair.cleared.size() == 2, "perched source pair");
        require(!caps(3, Cell.SOURCE).cleanAt(2, 3), "pool");
        require(!caps(1, Cell.SOURCE).put(2, 66, 3, Cell.FALLING).cleanAt(2, 3), "waterfall");
        require(!caps(1, Cell.SOURCE).put(3, 65, 3, Cell.SOLID).cleanAt(2, 3), "cliff");
        require(!caps(1, Cell.SOURCE).put(2, 64, 3, Cell.SOLID).cleanAt(2, 3), "spring");
        require(!caps(1, Cell.SOURCE).put(2, 64, 3, Cell.SOURCE).cleanAt(2, 3), "wetland");
        require(!caps(1, Cell.SOURCE).put(2, 64, 3, Cell.FLOW).cleanAt(2, 3), "feeding flow");
        Grid island = caps(8, Cell.SOIL).put(2, 64, 3, Cell.FLOW).put(5, 64, 3, Cell.PLANT)
                .put(4, 66, 3, Cell.CANE).put(4, 67, 3, Cell.CANE).put(8, 66, 3, Cell.PLANT);
        island.structures.add(new P(4, 67, 3));
        require(!island.cleanAt(2, 3) && island.cleared.isEmpty(), "structure protects entire group");
        island.structures.clear();
        require(island.cleanAt(2, 3) && island.cleared.size() == 11 && island.cells.size() == 2, "caps and plants");
        require(!caps(9, Cell.SOIL).cleanAt(2, 3), "large shelf");
        require(!caps(3, Cell.SOIL).put(4, 64, 3, Cell.SOLID).cleanAt(2, 3), "grounded bank");
        require(!caps(1, Cell.SOIL).put(2, 66, 3, Cell.SOLID).cleanAt(2, 3), "tree or slab");
        Grid enclosed = caps(1, Cell.SOIL).put(3, 65, 3, Cell.SOURCE).put(4, 65, 3, Cell.SOURCE)
                .put(3, 64, 3, Cell.FALLING).put(4, 64, 3, Cell.FALLING);
        require(enclosed.cleanAt(2, 3) && enclosed.cleared.size() == 3, "sources exposed by soil removal");
        for (int first : new int[]{-593, -592}) {
            Grid crossing = new Grid().put(-593, 67, -647, Cell.SOIL).put(-592, 67, -647, Cell.SOIL);
            crossing.level = crossing.neighbour = 68;
            require(crossing.cleanAt(first, -647) && crossing.cleared.size() == 1, "only own side");
            require(crossing.cleanAt(first == -593 ? -592 : -593, -647) && crossing.cells.isEmpty(), "both orders");
        }
        Grid rim = new Grid().put(-601, 67, -656, Cell.SOIL);
        rim.level = 68;
        rim.neighbour = 0;
        require(!rim.cleanAt(-601, -656), "dry edge not confirmed by plan");
        rim.bank = true;
        require(rim.cleanAt(-601, -656), "carved edge");
        Grid inland = caps(1, Cell.SOIL);
        inland.river = false;
        require(!inland.cleanAt(2, 3), "no lower stream");
        inland.river = true;
        inland.level = 0;
        require(!inland.cleanAt(2, 3), "no modeled wetland");
        inland.level = 65;
        require(!inland.cleanAt(2, 3), "exclusive level");
        System.out.println("WetlandRemnantPolicyTest: PASS");
    }
}
