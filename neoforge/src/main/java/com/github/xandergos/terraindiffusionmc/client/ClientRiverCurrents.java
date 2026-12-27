package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.TerrainDiffusionMc;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.NeoForgeMod;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.BitSet;

/** The client chunk owns the snapshot. A worker copy, when needed, has the same lifetime. */
@EventBusSubscriber(modid = TerrainDiffusionMc.FML_MOD_ID, value = Dist.CLIENT)
public final class ClientRiverCurrents {
    private ClientRiverCurrents() { }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) { clearOcean(event); }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) { clearOcean(event); }

    private static void clearOcean(ChunkEvent event) {
        if (event.getLevel() != null && event.getLevel().isClientSide())
            RiverOcean.publish(event.getLevel(), event.getChunk().getPos().toLong(), null);
    }

    /** NeoForge dispatches play payload handlers on the main thread by default. */
    public static void receive(ICommonPacketListener listener, ChunkPos pos, long[] entries) {
        Minecraft game = Minecraft.getInstance();
        var level = game.level;
        if (level == null || level.dimension() != Level.OVERWORLD || listener != game.getConnection()) return;
        var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk == null) return;
        BitSet dirty = new BitSet(level.getSectionsCount());
        // Deep beds can lie outside a renderer's local section slice.
        BlockPos.MutableBlockPos bed = new BlockPos.MutableBlockPos();
        int[] ocean = RiverCrest.ENABLED && ModList.get().isLoaded("physicsmod") ? new int[256] : null;
        SurfaceRiverCurrents.restore(chunk, entries, (x, z, column) -> {
            bed.set(pos.getBlockX(x), column.bedY(), pos.getBlockZ(z));
            if (!chunk.getBlockState(bed).isSolid()) return false;
            if (ocean != null) {
                var surface = chunk.getBlockState(bed.setY(column.waterY()));
                if (surface.is(Blocks.WATER) && surface.getFluidState().isSource())
                    ocean[x + (z << 4)] = RiverOceanMesh.pack(column.waterY(), column.flowX(), column.flowZ());
            }
            dirty.set(level.getSectionIndex(column.waterY()));
            return true;
        });
        if (ocean != null) RiverOcean.publish(level, pos.toLong(), dirty.isEmpty() ? null : ocean);
        // Meshing may have started before the current payload arrived.
        for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1))
            game.levelRenderer.setSectionDirty(pos.x, level.getSectionYFromSectionIndex(i), pos.z);
    }

    /** Revalidate the live water and bed. A chunk snapshot can outlive edits to either. */
    public static SurfaceRiverCurrents.Entry atFeet(LocalPlayer player) {
        var game = Minecraft.getInstance();
        if (player != game.player || player.level() != game.level || !player.isAlive()
                || player.isPassenger() || player.isSpectator() || player.noPhysics
                || player.getAbilities().flying || player.isFallFlying() || player.isAutoSpinAttack()
                || !player.isAffectedByFluids() || !player.isPushedByFluid(NeoForgeMod.WATER_TYPE.value())
                || player.isInFluidType((type, height) -> type != NeoForgeMod.WATER_TYPE.value())) return null;
        var pos = player.blockPosition();
        var current = get(pos);
        if (current == null || pos.getY() <= current.bedY() || pos.getY() > current.waterY()) return null;
        var state = game.level.getBlockState(pos);
        var fluid = state.getFluidState();
        boolean wetSlab = state.getBlock() instanceof SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM
                && fluid.getFluidType() == NeoForgeMod.WATER_TYPE.value();
        if (!(state.is(Blocks.WATER) || wetSlab) || player.canStandOnFluid(fluid)
                || pos.getY() + fluid.getHeight(game.level, pos) <= player.getY()
                || !game.level.getBlockState(pos.atY(current.bedY())).isSolid()) return null;
        return current;
    }

    public static void drift(LocalPlayer player, float retention) {
        if (!player.isInWater()) return;
        var current = atFeet(player);
        if (current == null) return;
        double speed = Math.hypot(current.flowX(), current.flowZ());
        double immersion = player.getFluidTypeHeight(NeoForgeMod.WATER_TYPE.value()) / player.getBbHeight();
        var velocity = player.getDeltaMovement();
        boolean floating = player.input.jumping && !player.input.shiftKeyDown && !player.isSwimming()
                && !player.isSprinting() && player.input.leftImpulse == 0 && player.input.forwardImpulse == 0;
        double downstream = (velocity.x * current.flowX() + velocity.z * current.flowZ()) / speed;
        double scale = RiverPlayerDrift.impulseScale(speed, player.onGround(), immersion, retention,
                downstream, floating ? -velocity.y : 0);
        player.setDeltaMovement(velocity.add(current.flowX() * scale, 0, current.flowZ() * scale));
    }

    public static SurfaceRiverCurrents.Entry get(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        if (level == null || level.dimension() != Level.OVERWORLD) return null;
        LevelChunk chunk;
        try {
            // Only inspect the loaded client slot. Never read live block states from a mesh worker.
            chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        } catch (ArrayIndexOutOfBoundsException resized) {
            // 1.21.1 can replace the slot array between index calculation and lookup on a view-distance change.
            return null;
        }
        return chunk == null ? null : SurfaceRiverCurrents.get(chunk, pos.getX() & 15, pos.getZ() & 15);
    }
}
