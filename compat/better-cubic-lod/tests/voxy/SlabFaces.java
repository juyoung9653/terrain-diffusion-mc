import me.cortex.voxy.client.core.model.ModelFactory;
import me.cortex.voxy.client.core.model.ModelQueries;
import me.cortex.voxy.client.core.rendering.building.RenderDataFactory;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Method;
import java.util.Arrays;

// Invoke the installed mesher with one model at a time, with and without a section boundary.
public final class SlabFaces {
    static final String[] NAMES = {"air", "full", "bottom", "top"};
    static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    static final String[] SITES = {"inside", "across", "edge-in"};
    static final int[] STRIDE = {1024, 32, 1};
    static final int[] NEIGHBOR = {2, 3, 4, 5, 0, 1};

    static Method select(String name, Class<?>... types) throws Exception {
        var method = RenderDataFactory.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    static boolean emit(ModelFactory models, int from, int to, int face, int site) throws Exception {
        var factory = new RenderDataFactory(null, models, false);
        int axis = face / 2;
        int direction = (face & 1) == 1 ? 1 : -1;
        int layer = site == 0 ? 16 : ((site == 1) == (direction == 1) ? 31 : 0);
        int index = 16 * (1024 + 32 + 1) + (layer - 16) * STRIDE[axis];
        var data = new long[32768];
        data[index] = (long) from << 27;
        if (site == 1) {
            var neighbors = RenderDataFactory.class.getDeclaredField("neighboringFaces");
            neighbors.setAccessible(true);
            ((long[]) neighbors.get(factory))[NEIGHBOR[face] * 1024 + 16 * 33] = (long) to << 27;
        } else {
            data[index + direction * STRIDE[axis]] = (long) to << 27;
        }
        MemoryUtil.quads.clear();
        select("prepareSectionData", long[].class).invoke(factory, (Object) data);
        select("generateYZFaces").invoke(factory);
        select("generateXFaces").invoke(factory);
        for (long q : MemoryUtil.quads) {
            int block = (int) (q >>> 26) & 65535;
            int pos = (int) ((q >>> 21) & 31) + 32 * (int) ((q >>> 11) & 31) + 1024 * (int) ((q >>> 16) & 31);
            if (pos == index && block == from && (q & 7) == face) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        var models = new ModelFactory();
        for (int i = 1; i <= 3; i++) models.metadata[i] = Long.parseUnsignedLong(args[i-1], 16);
        int[] mismatches = new int[3];
        int count = 0;
        int unexpected = 0;
        boolean baseline = args.length == 4 && args[3].equals("baseline");
        for (int from = 1; from <= 3; from++) {
            int occludes = 0;
            for (int face = 0; face < 6; face++) {
                if (ModelQueries.faceOccludes(models.metadata[from], face)) occludes |= 1 << face;
                for (int to = 0; to <= 3; to++) {
                    if (from != 1 && to > 1) continue;
                    // Geometry only. A gap remains if a slab has an inset horizontal surface
                    // facing a full cube, regardless of which section contains the cube.
                    boolean visible = to == 0 || (from == 1
                            ? to == 2 && face != 1 || to == 3 && face != 0
                            : from == 2 && face == 1 || from == 3 && face == 0);
                    for (int site = 0; site < 3; site++) {
                        boolean actual = emit(models, from, to, face, site);
                        boolean knownGap = site != 0 && to == 1 &&
                                ((from == 2 && face == 1) || (from == 3 && face == 0));
                        if (actual != (visible && !(baseline && knownGap))) unexpected++;
                        if (actual != visible) {
                            mismatches[site]++;
                            System.out.printf("MISMATCH %s -> %s %s %s expected=%s actual=%s%n",
                                    NAMES[from], NAMES[to], FACES[face], SITES[site], visible, actual);
                        }
                        count++;
                    }
                }
            }
            System.out.printf("%s hex=%x occludes=%d full=%s%n", NAMES[from], models.metadata[from],
                    occludes, ModelQueries.isFullyOpaque(models.metadata[from]));
        }
        System.out.printf("checked=%d mismatches(inside,across,edge-in)=%s%n", count, Arrays.toString(mismatches));
        if (count != 144 || unexpected != 0)
            throw new AssertionError("Unexpected boundary results: " + unexpected);
    }
}
