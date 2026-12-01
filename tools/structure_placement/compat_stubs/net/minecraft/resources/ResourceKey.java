package net.minecraft.resources;

public record ResourceKey<T>(Object registry, ResourceLocation location) {
    public static <T> ResourceKey<T> create(Object registry, ResourceLocation location) {
        return new ResourceKey<>(registry, location);
    }
}
