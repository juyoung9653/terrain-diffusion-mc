package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.StructureDesigns;
import com.google.gson.JsonElement;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.function.ToIntFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Keep the companion's shared preflight/generation shuffle and separate bastion roll. */
@Pseudo
@Mixin(targets="tdfamilyorder.FamilyOrder",remap=false)
public abstract class StructureFamilyOrderMixin {
    @ModifyExpressionValue(method="load",at=@At(value="INVOKE",
            target="Lcom/google/gson/JsonParser;parseReader(Ljava/io/Reader;)Lcom/google/gson/JsonElement;"),require=1)
    private static JsonElement terrainDiffusion$designs(JsonElement roster) {
        return StructureDesigns.byDesign(roster);
    }

    @ModifyArg(method="arrange",at=@At(value="INVOKE",ordinal=0,
            target="Ltdfamilyorder/FamilyOrder;draw(Ljava/util/ArrayList;Ljava/util/function/ToIntFunction;Ljava/util/SplittableRandom;)Ljava/lang/Object;"),
            index=1,require=1)
    private static ToIntFunction<String> terrainDiffusion$size(ToIntFunction<String> original) {
        return key -> key.length()>1 && key.charAt(1)=='/' ? key.charAt(0)-'0' : original.applyAsInt(key);
    }
}
