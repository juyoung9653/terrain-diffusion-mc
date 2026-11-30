package com.github.xandergos.terraindiffusionmc.world;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/** Immutable decoder identity, checked under Minecraft's world lock before initial chunk generation. */
public final class WorldDecoderIdentity {
    private static final Pattern ID = Pattern.compile("fp(?:16|32):[0-9a-f]{64}");

    private WorldDecoderIdentity() {}

    /** Returns false for an unmarked old world until its owner confirms the historical decoder. */
    public static boolean check(Path world, String active, boolean mayRecord) {
        Path marker = world.resolve("data/terrain_diffusion_decoder.txt");
        if (!ID.matcher(active).matches()) throw new IllegalArgumentException("Invalid active decoder identity");
        try {
            if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
                if (!mayRecord) return false;
                Files.createDirectories(marker.getParent());
                Path pending = Files.createTempFile(marker.getParent(), "terrain_diffusion_decoder", ".tmp");
                try {
                    Files.writeString(pending, active + "\n", StandardCharsets.US_ASCII);
                    Files.move(pending, marker, StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(pending);
                }
            }
            String saved = Files.readString(marker, StandardCharsets.US_ASCII).strip();
            if (!ID.matcher(saved).matches())
                throw new IllegalStateException("Invalid saved terrain decoder identity at " + marker);
            if (!saved.equals(active))
                throw new IllegalStateException("This world's terrain decoder is " + saved + ", configured decoder is "
                        + active + ". Restore the world's decoder model and inference.decoder_precision before generating chunks.");
            return true;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read or record this world's terrain decoder: " + marker, error);
        }
    }
}
