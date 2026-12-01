package net.minecraft.core;

import java.util.Optional;
import net.minecraft.resources.ResourceKey;

public class Holder<T> {
    private final T value;
    private final ResourceKey<T> key;

    public Holder(T value, ResourceKey<T> key) {
        this.value = value;
        this.key = key;
    }

    public T value() {
        return value;
    }

    public Optional<ResourceKey<T>> unwrapKey() {
        return Optional.ofNullable(key);
    }

    public boolean is(ResourceKey<?> candidate) {
        return candidate.equals(key);
    }
}
