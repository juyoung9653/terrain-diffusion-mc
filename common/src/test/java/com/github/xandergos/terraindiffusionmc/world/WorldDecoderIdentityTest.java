package com.github.xandergos.terraindiffusionmc.world;

import java.nio.file.Files;
import java.nio.file.Path;

public final class WorldDecoderIdentityTest {
    public static void main(String[] args) throws Exception {
        Path world = Files.createTempDirectory("td-decoder-identity-");
        Path data = world.resolve("data");
        Path marker = data.resolve("terrain_diffusion_decoder.txt");
        try {
            for (String precision : new String[]{"fp16", "fp32"}) {
                String identity = precision + ":" + "a".repeat(64);
                check(!WorldDecoderIdentity.check(world, identity, false), "unmarked legacy world");
                check(!Files.exists(data), "legacy check wrote a directory");
                check(WorldDecoderIdentity.check(world, identity, true), "initial publication");
                check(WorldDecoderIdentity.check(world, identity, false), "restart with the saved decoder");
                reject(world, (precision.equals("fp16") ? "fp32:" : "fp16:") + "a".repeat(64));
                reject(world, precision + ":" + "b".repeat(64));
                check(Files.readString(marker).strip().equals(identity), "mismatch replaced the saved decoder");
                Files.writeString(marker, "truncated");
                reject(world, identity);
                check(Files.readString(marker).equals("truncated"), "incorrectly replaced damaged marker");
                Files.delete(marker);
                Files.delete(data);
            }
        } finally {
            Files.deleteIfExists(marker);
            Files.deleteIfExists(data);
            Files.deleteIfExists(world);
        }
        System.out.println("WorldDecoderIdentityTest: PASS");
    }

    private static void reject(Path world, String active) {
        try { WorldDecoderIdentity.check(world, active, true); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("expected saved decoder check to fail");
    }

    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
