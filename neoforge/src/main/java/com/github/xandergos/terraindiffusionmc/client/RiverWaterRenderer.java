package com.github.xandergos.terraindiffusionmc.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

/** Optional APIs, resolved once on the client. No shader edits, new impulses, or retained worlds. */
final class RiverWaterRenderer {
    private static MethodHandle iris = iris();
    private static Ocean ocean = ocean();

    private RiverWaterRenderer() { }

    private static MethodHandle iris() {
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            return MethodHandles.publicLookup().unreflect(api.getMethod("isShaderPackInUse"))
                    .bindTo(api.getMethod("getInstance").invoke(null));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    private record Ocean(MethodHandle enabled, MethodHandle mod, MethodHandle world,
                         MethodHandle water, MethodHandle offset) { }

    private static Ocean ocean() {
        try {
            var lookup = MethodHandles.publicLookup();
            var config = Class.forName("net.diebuddies.config.ConfigClient");
            var mod = Class.forName("net.diebuddies.physics.PhysicsMod");
            var world = mod.getMethod("getPhysicsWorld");
            var water = world.getReturnType().getMethod("getOceanWorld");
            return new Ocean(lookup.unreflect(config.getMethod("areOceanPhysicsEnabled")),
                    lookup.unreflect(mod.getMethod("getInstanceNullable", Level.class)),
                    lookup.unreflect(world), lookup.unreflect(water), lookup.unreflect(
                    water.getReturnType().getMethod("calculateYOffset", double.class, double.class, double.class)));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    static boolean needsCrests() {
        if (iris != null) {
            try {
                if ((boolean) iris.invokeExact()) return true;
            } catch (Throwable failure) {
                iris = null;
                warn(failure);
            }
        }
        if (ocean != null) {
            try {
                return (boolean) ocean.enabled.invokeExact();
            } catch (Throwable failure) {
                ocean = null;
                warn(failure);
            }
        }
        return false;
    }

    static double surface(ClientLevel level, double x, int waterY, double z) {
        double y = waterY + 8.0 / 9.0 + .012;
        if (ocean == null) return y;
        try {
            if (!(boolean) ocean.enabled.invokeExact()) return y;
            Object mod = ocean.mod.invoke(level);
            if (mod == null) return y;
            Object world = ocean.world.invoke(mod);
            if (world == null) return y;
            Object water = ocean.water.invoke(world);
            if (water == null) return y;
            double offset = (double) ocean.offset.invoke(water, x, y, z);
            return Double.isFinite(offset) ? y + offset : y;
        } catch (Throwable failure) {
            ocean = null;
            warn(failure);
            return y;
        }
    }

    private static void warn(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
        LoggerFactory.getLogger(RiverWaterRenderer.class).warn("Optional river water integration disabled", failure);
    }
}
