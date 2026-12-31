package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.world.structure.JigsawJointLookup;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.entity.JigsawBlockEntity.JointType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

@Mixin(JigsawBlock.class)
abstract class JigsawJointLookupMixin {
    @Unique private static final boolean td$enabled = Boolean.getBoolean("td.structure.jigsawJointCache")
            && JigsawJointLookup.compatible();
    @Unique private static final boolean td$trace = Boolean.getBoolean("td.structure.jigsawJointCache.trace");
    @Unique private static final AtomicBoolean td$reported = new AtomicBoolean();

    /** Keep the attach predicate, orientation handles, target checks and fallback in the game. */
    @WrapOperation(method = "canAttach", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/JigsawBlockEntity$JointType;byName(Ljava/lang/String;)Ljava/util/Optional;"),
            require = 0)
    private static Optional<JointType> td$reuseKnownJoint(String name, Operation<Optional<JointType>> original) {
        if (!td$enabled) return original.call(name);
        var known = JigsawJointLookup.known(name);
        if (known == null) return original.call(name);
        if (td$trace && !td$reported.get() && td$reported.compareAndSet(false, true)) {
            System.out.println("[TD] Reusing vanilla jigsaw joint name lookup");
        }
        return known;
    }
}
