package net.minecraft.resources;

public record ResourceLocation(String namespace, String path) {
    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    public static ResourceLocation parse(String value) {
        String[] parts = value.split(":", 2);
        return new ResourceLocation(parts[0], parts[1]);
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }
}
