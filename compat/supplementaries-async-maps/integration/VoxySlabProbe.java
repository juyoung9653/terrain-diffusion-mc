package dev.juyoung.tradetest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.VoxyRenderSystem;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import me.cortex.voxy.client.core.model.ModelQueries;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Observe existing Voxy models without registering states, baking new models or requesting chunks. */
final class VoxySlabProbe {
    static JsonObject sample(Minecraft mc) {
        var result = new JsonObject();
        try {
            var renderer = IGetVoxyRenderSystem.getNullable();
            if (renderer == null || mc.level == null || mc.player == null)
                throw new IllegalStateException("Voxy renderer or world unavailable");
            var service = VoxyRenderSystem.class.getDeclaredField("modelService");
            service.setAccessible(true);
            var factory = ((ModelBakerySubsystem) service.get(renderer)).factory;
            var records = new JsonArray();
            result.add("models", records);
            result.addProperty("faceOrder", "down up north south west east");
            int baked = 0;
            // getIdForBlockState registers missing states. Only enumerate existing entries instead.
            for (var entry : renderer.getEngine().getMapper().getStateEntries()) {
                BlockState state = entry.state;
                boolean slab = state.hasProperty(BlockStateProperties.SLAB_TYPE);
                if (!(slab || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.STONE)
                        || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.SNOW))) continue;
                var row = new JsonObject();
                row.addProperty("blockId", entry.id);
                row.addProperty("state", state.toString());
                row.addProperty("mipOpacity", entry.opacity);
                records.add(row);
                if (!factory.hasModelForBlockId(entry.id)) continue;
                int id = factory.getModelId(entry.id);
                long meta = factory.getModelMetadataFromClientId(id);
                row.addProperty("modelId", id);
                row.addProperty("hex", Long.toHexString(meta));
                row.addProperty("fullyOpaque", ModelQueries.isFullyOpaque(meta));
                row.addProperty("translucent", ModelQueries.isTranslucent(meta));
                int occludes = 0;
                for (int i=0; i<6; i++) if (ModelQueries.faceOccludes(meta, i)) occludes |= 1 << i;
                row.addProperty("occludes", occludes);
                if (slab) baked++;
            }
            result.addProperty("bakedSlabStates", baked);
            var pairs = new JsonArray();
            result.add("adjacentPairs", pairs);
            var player = mc.player.blockPosition();
            var pos = new BlockPos.MutableBlockPos();
            for (int dz=-3; dz<=3 && pairs.size()<16; dz++) {
                for (int dx=-2; dx<=2 && pairs.size()<16; dx++) {
                    var chunk = mc.level.getChunkSource().getChunkNow((player.getX() >> 4)+dx, (player.getZ() >> 4)+dz);
                    if (chunk == null) continue;
                    int before = pairs.size();
                    for (int y=player.getY(); y>=player.getY()-100 && before == pairs.size(); y--) {
                        for (int x=1; x<=14 && before == pairs.size(); x+=2) {
                            for (int z=1; z<=14 && before == pairs.size(); z+=2) {
                                pos.set(chunk.getPos().getMinBlockX()+x, y, chunk.getPos().getMinBlockZ()+z);
                                var state = chunk.getBlockState(pos);
                                if (!state.hasProperty(BlockStateProperties.SLAB_TYPE)) continue;
                                for (var dir : Direction.Plane.HORIZONTAL) {
                                    var other = chunk.getBlockState(pos.relative(dir));
                                    if (!(other.is(Blocks.GRASS_BLOCK) || other.is(Blocks.DIRT) || other.is(Blocks.STONE)
                                            || other.is(Blocks.SNOW_BLOCK))) continue;
                                    var pair = new JsonObject();
                                    pair.addProperty("position", pos.toShortString());
                                    pair.addProperty("slab", state.toString());
                                    pair.addProperty("direction", dir.getName());
                                    pair.addProperty("neighbor", other.toString());
                                    pairs.add(pair);
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            result.addProperty("status", baked == 0 ? "no baked slab model" : "observed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            result.addProperty("status", "unavailable");
            result.addProperty("reason", failure.toString());
        }
        return result;
    }
}
