package com.github.xandergos.terraindiffusionmc.world.ecology;

import java.util.Random;

/** Minecraft 1.21.1 WorldgenRandom. The independent palette gives each feature
 * a separate Xoroshiro128++ stream at the chunk's minimum block coordinates. */
final class PlacementRandom extends Random {
    private long a, b;

    PlacementRandom(long seed, int x, int z, int step, int index) {
        super(seed);
        long decoration = (x * (nextLong() | 1) + z * (nextLong() | 1)) ^ seed;
        setSeed(decoration + step * 10000L + index);
    }

    private static long mix(long v) {
        v = (v ^ (v >>> 30)) * 0xbf58476d1ce4e5b9L;
        v = (v ^ (v >>> 27)) * 0x94d049bb133111ebL;
        return v ^ (v >>> 31);
    }

    @Override public void setSeed(long seed) {
        long start = seed ^ 0x6a09e667f3bcc909L;
        a = mix(start);
        b = mix(start + 0x9e3779b97f4a7c15L);
    }

    @Override protected int next(int bits) {
        long out = Long.rotateLeft(a + b, 17) + a;
        b ^= a;
        a = Long.rotateLeft(a, 49) ^ b ^ (b << 21);
        b = Long.rotateLeft(b, 28);
        return (int) (out >>> (64 - bits));
    }
}
