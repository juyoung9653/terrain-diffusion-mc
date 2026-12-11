package com.github.xandergos.terraindiffusionmc.world;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.util.SimpleBitStorage;

/** 1.21 saved-chunk fixtures, independent of worldgen and native inference. */
public final class ExplorerSavedBiomeTest {
    public static void main(String[] args) {
        int x = -18, z = 53, minY = -64, height = 384;
        var root = new CompoundTag();
        root.putString("Status", "minecraft:full");
        root.putInt("xPos", -2); root.putInt("zPos", 3); root.putInt("yPos", -4);
        var heights = new SimpleBitStorage(9, 256);
        heights.set(5 * 16 + 14, 53); // highest taken y = -12
        var maps = new CompoundTag(); maps.putLongArray("WORLD_SURFACE", heights.getRaw()); root.put("Heightmaps", maps);
        var section = new CompoundTag(); section.putByte("Y", (byte) -1);
        var sections = new ListTag(); sections.add(section); root.put("sections", sections);
        var biomes = new CompoundTag(); section.put("biomes", biomes);
        var palette = new ListTag(); biomes.put("palette", palette); palette.add(StringTag.valueOf("test:one"));
        var single = ExplorerWorldBiomes.savedSurface(root, x, z, minY, height);
        if (single == null || single.y() != -12 || !single.id().equals("test:one")) throw new AssertionError("singleton");
        for (int i = 1; i <= 4; i++) palette.add(StringTag.valueOf("test:entry_" + i));
        var packed = new SimpleBitStorage(3, 64);
        packed.set(1 * 16 + 1 * 4 + 3, 4); // quart Y/Z/X, across the non-straddling long boundary
        biomes.putLongArray("data", packed.getRaw());
        var mixed = ExplorerWorldBiomes.savedSurface(root, x, z, minY, height);
        if (mixed == null || !mixed.id().equals("test:entry_4")) throw new AssertionError("packed");
        if (ExplorerWorldBiomes.savedSurface(root, x - 16, z, minY, height) != null) throw new AssertionError("relocated");
        biomes.remove("data");
        if (ExplorerWorldBiomes.savedSurface(root, x, z, minY, height) != null) throw new AssertionError("truncated");
        root.putString("Status", "minecraft:biomes");
        if (ExplorerWorldBiomes.savedSurface(root, x, z, minY, height) != null) throw new AssertionError("partial");
        System.out.println("ExplorerSavedBiomeTest: PASS");
    }
}
