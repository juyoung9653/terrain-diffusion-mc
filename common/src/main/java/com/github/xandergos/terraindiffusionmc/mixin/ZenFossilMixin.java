package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.Optional;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilPieces;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;

@Mixin(NetherFossilStructure.class)
public abstract class ZenFossilMixin {
    // Keep native soul-sand search, rotation and piece serialization. Only the template namespace changes.
    @ModifyReturnValue(method="findGenerationPoint",at=@At("RETURN"),require=1)
    private Optional<Structure.GenerationStub> terrainDiffusion$fossil(Optional<Structure.GenerationStub> result,
                                                                      Structure.GenerationContext context) {
        if (result.isEmpty()) return result;
        var id = context.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey((Structure)(Object)this);
        if (id==null || !id.getNamespace().equals("zens_better_nether_fossils")) return result;
        var pos = result.get().position();
        return Optional.of(new Structure.GenerationStub(pos, builder -> {
            var rotation = Rotation.getRandom(context.random());
            var template = ResourceLocation.fromNamespaceAndPath(id.getNamespace(),
                    "nether_fossils/fossil_"+(1+context.random().nextInt(14)));
            builder.addPiece(new NetherFossilPieces.NetherFossilPiece(context.structureTemplateManager(),template,pos,rotation));
        }));
    }
}
