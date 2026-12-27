package net.minecraft.core;

import java.util.Optional;
import java.util.Set;
import net.minecraft.resources.ResourceKey;

public class Holder<T> {
    private final T value;
    private final ResourceKey<T> key;

    private final Set<String> tags;

    public Holder(T value, ResourceKey<T> key, String... tags) {
        this.value = value;
        this.key = key;
        this.tags = Set.of(tags);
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

    public boolean is(String tag) {
        return tags.contains(tag);
    }
}
