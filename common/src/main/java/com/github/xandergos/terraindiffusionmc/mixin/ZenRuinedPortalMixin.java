package com.github.xandergos.terraindiffusionmc.mixin;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalStructure;

@Mixin(RuinedPortalStructure.class)
public abstract class ZenRuinedPortalMixin {
    // Use the selected template for both size checks and the saved piece, including giant portals.
    @ModifyExpressionValue(method="findGenerationPoint",at=@At(value="INVOKE",
            target="Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;"),
            require=2,allow=2)
    private ResourceLocation terrainDiffusion$portal(ResourceLocation template, Structure.GenerationContext context) {
        var id = context.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey((Structure)(Object)this);
        return id!=null && id.getNamespace().equals("zens_better_ruined_portals")
                ? ResourceLocation.fromNamespaceAndPath(id.getNamespace(),template.getPath()) : template;
    }
}
