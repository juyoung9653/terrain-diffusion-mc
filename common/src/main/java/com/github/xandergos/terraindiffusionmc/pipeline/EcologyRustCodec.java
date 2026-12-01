package com.github.xandergos.terraindiffusionmc.pipeline;

import com.sun.jna.Library;
import com.sun.jna.Native;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;

final class EcologyRustCodec {
    private static final String LIBRARY = "/native/windows-x86_64/td_ecology.dll";
    private static final System.Logger LOG = System.getLogger(EcologyRustCodec.class.getName());
    private static final Binding BINDING = load();

    interface Binding extends Library {
        int ecology_pack(byte[] source, int length, byte[] output, int capacity);
        int ecology_unpack(byte[] source, int length, byte[] output, int capacity);
    }

    private static Binding load() {
        if (!System.getProperty("os.name", "").startsWith("Windows")
                || !"amd64".equalsIgnoreCase(System.getProperty("os.arch"))
                || Boolean.getBoolean("td.ecology.disableRust")) return null;
        try {
            File dll = Native.extractFromResourcePath(LIBRARY, EcologyRustCodec.class.getClassLoader());
            Binding binding = Native.load(dll.getAbsolutePath(), Binding.class);
            // Resolve both exports and check the exact library before retaining any tile.
            byte[] zeroes = new byte[64], encoded = new byte[96], decoded = new byte[64];
            int size = binding.ecology_pack(zeroes, zeroes.length, encoded, encoded.length);
            if (size <= 0 || size >= zeroes.length
                    || binding.ecology_unpack(encoded, size, decoded, decoded.length) != decoded.length
                    || !Arrays.equals(zeroes, decoded)) throw new IllegalStateException("Invalid LZ4 library");
            LOG.log(System.Logger.Level.INFO, "Rust LZ4 ecology compression enabled");
            return binding;
        } catch (IOException | LinkageError | RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Using DEFLATE for ecology tiles", failure);
            return null;
        }
    }

    static byte[] tryPack(byte[] raw) {
        if (BINDING == null || raw.length == 0) return null;
        long capacity = 20L + raw.length * 110L / 100L; // lz4_flex::block::get_maximum_output_size
        if (capacity > Integer.MAX_VALUE) return null;
        byte[] output = new byte[(int) capacity];
        int length = BINDING.ecology_pack(raw, raw.length, output, output.length);
        if (length <= 0 || length > output.length) return null;
        boolean compressed = length < raw.length;
        byte[] payload = compressed ? output : raw;
        byte[] packed = new byte[Math.addExact(1, compressed ? length : raw.length)];
        packed[0] = (byte) (compressed ? 2 : 0);
        System.arraycopy(payload, 0, packed, 1, packed.length - 1);
        return packed;
    }

    static byte[] unpack(byte[] packed, int size) {
        if (BINDING == null || size <= 0 || packed.length < 2) throw new IllegalStateException("Invalid LZ4 ecology tile");
        byte[] block = Arrays.copyOfRange(packed, 1, packed.length);
        byte[] raw = new byte[size];
        if (BINDING.ecology_unpack(block, block.length, raw, size) != size) throw new IllegalStateException("Invalid LZ4 ecology tile");
        return raw;
    }
}
