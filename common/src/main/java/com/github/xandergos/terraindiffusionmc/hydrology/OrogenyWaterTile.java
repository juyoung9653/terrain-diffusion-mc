package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;
import java.util.BitSet;

/** Planned terrain and water in block coordinates. All arrays are [z][x]. */
public final class OrogenyWaterTile {
    public static final short NONE = Short.MIN_VALUE;

    public final int minX, minZ, width, height;
    /** Top solid block, including dry bank corrections. */
    public final short[][] surfaceY;
    /** Top water block, inclusive. */
    public final short[][] waterY;
    public final boolean[][] isLake, nearMouth, coastalLink, loweredSources;
    /** Actual downstream D8 direction. (0, 0) has no routed flow. */
    public final byte[][] downstreamX, downstreamZ;
    /** Full width in blocks and distance from the center as a fraction of half-width. */
    public final float[][] channelWidth, channelOffset;
    /** Surface present before fitting. The writer uses it to avoid unsupported sand and gravel lips. */
    short[][] bankGroundY;
    byte[][] bankDrop;
    BitSet plains;
    /** New cells of a completed cross-region channel, until its final bed pass. */
    BitSet transferred;
    short[] plainWaterTargets;
    private short[][] contourBankY;

    public boolean fitsContours() {
        return contourBankY != null;
    }

    void beginContours() {
        if (fitsContours()) return;
        contourBankY = new short[height][width];
        for (short[] row : contourBankY) Arrays.fill(row, NONE);
    }

    void setContourBank(int z, int x, int y) {
        contourBankY[z][x] = surfaceY[z][x] = (short) y;
    }

    public int contourBank(int z, int x) {
        return fitsContours() ? contourBankY[z][x] : NONE;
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
        this.coastalLink = new boolean[height][width];
        this.loweredSources = new boolean[height][width];
        this.channelWidth = new float[height][width];
        this.channelOffset = new float[height][width];
    }

    public boolean contains(int x, int z) {
        return x >= minX && x - minX < width && z >= minZ && z - minZ < height;
    }

    public short originalWaterY(int x, int z) {
        if (!contains(x, z)) return NONE;
        int row = z - minZ, column = x - minX;
        short water = waterY[row][column];
        if (water == NONE) return NONE;
        int drop = fitsBanks() ? bankDrop[row][column] : loweredSources[row][column] ? 1 : 0;
        return (short) (water + drop);
    }

    public boolean fitsBanks() {
        return bankGroundY != null;
    }

    public boolean fitsPlains() {
        return plains != null;
    }

    public boolean plainsAdjusted(int z, int x) {
        return plains != null && plains.get(z * width + x);
    }

    /** Raw channel surface minus the final surface, negative when recovering an overcut bed. */
    public int bankDrop(int z, int x) {
        return fitsBanks() ? bankDrop[z][x] : loweredSources[z][x] ? 1 : 0;
    }
}
