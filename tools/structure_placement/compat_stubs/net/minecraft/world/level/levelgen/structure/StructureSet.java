package net.minecraft.world.level.levelgen.structure;

import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

public class StructureSet {
    private final List<StructureSelectionEntry> entries;
    private final StructurePlacement placement;

    public StructureSet(List<StructureSelectionEntry> entries, StructurePlacement placement) {
        this.entries = entries;
        this.placement = placement;
    }

    public List<StructureSelectionEntry> structures() {
        return entries;
    }

    public StructurePlacement placement() {
        return placement;
    }

    public record StructureSelectionEntry(Holder<Structure> structure) {}
}
