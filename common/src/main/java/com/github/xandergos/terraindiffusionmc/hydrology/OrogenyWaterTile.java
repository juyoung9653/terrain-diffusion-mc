package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;

/** Planned terrain and water in block coordinates. All arrays are [z][x]. */
public final class OrogenyWaterTile {
    public static final short NONE = Short.MIN_VALUE;

    public final int minX, minZ, width, height;
    /** Top solid block, including dry bank corrections. */
    public final short[][] surfaceY;
    /** Top water block, inclusive. */
    public final short[][] waterY;
    public final boolean[][] isLake, nearMouth;
    /** Actual downstream D8 direction. (0, 0) has no routed flow. */
    public final byte[][] downstreamX, downstreamZ;
    /** Full width in blocks and distance from the center as a fraction of half-width. */
    public final float[][] channelWidth, channelOffset;
    boolean banksFitted;

    public boolean hasWater(int x, int z) {
        return contains(x, z) && waterY[z - minZ][x - minX] != NONE;
    }

    public OrogenyWaterTile(int minX, int minZ, int width, int height) {
        this(minX, minZ, new short[height][width], new short[height][width], new boolean[height][width],
                new byte[height][width], new byte[height][width], new boolean[height][width]);
        for (int z = 0; z < height; z++) {
            Arrays.fill(surfaceY[z], NONE);
            Arrays.fill(waterY[z], NONE);
        }
    }

    public OrogenyWaterTile(int minX, int minZ, short[][] surfaceY, short[][] waterY, boolean[][] isLake,
                            byte[][] downstreamX, byte[][] downstreamZ, boolean[][] nearMouth) {
        this.minX = minX;
        this.minZ = minZ;
        this.height = waterY.length;
        this.width = height == 0 ? 0 : waterY[0].length;
        this.surfaceY = surfaceY;
        this.waterY = waterY;
        this.isLake = isLake;
        this.downstreamX = downstreamX;
        this.downstreamZ = downstreamZ;
        this.nearMouth = nearMouth;
        this.channelWidth = new float[height][width];
        this.channelOffset = new float[height][width];
    }

    public boolean contains(int x, int z) {
        return x >= minX && x - minX < width && z >= minZ && z - minZ < height;
    }
}
