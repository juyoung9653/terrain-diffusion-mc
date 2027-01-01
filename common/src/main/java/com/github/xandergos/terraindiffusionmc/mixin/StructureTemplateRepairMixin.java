package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureResourceRepairs;
import com.github.xandergos.terraindiffusionmc.world.structure.ZenStructureResources;
import com.github.xandergos.terraindiffusionmc.world.structure.VillagesUnboundCompatibility;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.util.Optional;
import java.util.function.Predicate;

/** Repair only selected data-pack NBT, before vanilla data fixing. Generated world templates still win. */
@Mixin(StructureTemplateManager.class)
public abstract class StructureTemplateRepairMixin {
    @Shadow private ResourceManager resourceManager;
    @Shadow public abstract StructureTemplate readStructure(CompoundTag nbt);

    @Inject(method = "loadFromResource", at = @At("HEAD"), cancellable = true, require = 1)
    private void terrainDiffusion$repairTemplate(ResourceLocation id, CallbackInfoReturnable<Optional<StructureTemplate>> cir) {
        String key = id.toString();
        boolean village = VillagesUnboundCompatibility.matchesTemplate(key);
        boolean legacy = key.equals("epic:epic_dungeon/rooms/room15");
        var split = ZenStructureResources.template(resourceManager,id);
        if (split.isEmpty() && !village && !legacy && !StructureResourceRepairs.matchesTemplate(key)) return;

        var source = split.or(() -> resourceManager.getResource(id.withPath("structure/" + id.getPath() + ".nbt")));
        if (source.isEmpty() && legacy)
            source = resourceManager.getResource(id.withPath("structures/" + id.getPath() + ".nbt"));
        if (source.isEmpty()) return;
        try (var stream = new BufferedInputStream(source.get().open())) {
            CompoundTag tag = NbtIo.readCompressed(stream, NbtAccounter.unlimitedHeap());
            var pools = FileToIdConverter.json("worldgen/template_pool");
            Predicate<String> exists = pool -> resourceManager.getResource(pools.idToFile(ResourceLocation.parse(pool))).isPresent();
            if (village) tag = VillagesUnboundCompatibility.adaptTemplate(key, tag, exists);
            else if (!legacy && split.isEmpty()) tag = StructureResourceRepairs.adaptTemplate(key, tag, exists);
            cir.setReturnValue(Optional.of(readStructure(tag)));
        } catch (IOException | RuntimeException exception) {
            LogUtils.getLogger().warn("TD could not adapt template {}, using original resource", id, exception);
        }
    }
}
