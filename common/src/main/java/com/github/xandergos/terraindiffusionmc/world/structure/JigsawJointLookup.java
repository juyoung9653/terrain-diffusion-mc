package com.github.xandergos.terraindiffusionmc.world.structure;

import net.minecraft.world.level.block.entity.JigsawBlockEntity.JointType;

import java.util.Optional;

/** Immutable answers for the two vanilla joint tags in 1.21.1. */
public final class JigsawJointLookup {
    private static final Optional<JointType> ALIGNED = Optional.of(JointType.ALIGNED);
    private static final Optional<JointType> ROLLABLE = Optional.of(JointType.ROLLABLE);

    private JigsawJointLookup() {}

    /** Check the active enum mapper before using its immutable answers. */
    public static boolean compatible() {
        return ALIGNED.equals(JointType.byName(JointType.ALIGNED.getSerializedName()))
                && ROLLABLE.equals(JointType.byName(JointType.ROLLABLE.getSerializedName()));
    }

    /** Return null for any name that the active game implementation should handle. */
    public static Optional<JointType> known(String name) {
        if (JointType.ALIGNED.getSerializedName().equals(name)) return ALIGNED;
        if (JointType.ROLLABLE.getSerializedName().equals(name)) return ROLLABLE;
        return null;
    }
}
