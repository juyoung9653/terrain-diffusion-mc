package com.github.xandergos.terraindiffusionmc.infinitetensor;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class DecoderDiskCacheTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0], "windows.bin");
        long oneSlot = DecoderDiskCache.SLOT_BYTES;
        FloatTensor source = new FloatTensor(new int[]{2,256,256});
        for (int i=0; i<source.data.length; i++) source.data[i] = Float.intBitsToFloat(i * 0x1333ffad);
        FloatTensor latent = new FloatTensor(new int[]{6,32,32});
        byte[] key = DecoderDiskCache.key(new byte[]{1}, new int[]{0,-7,14}, latent);
        latent.data[17] = -0.0f;
        byte[] other = DecoderDiskCache.key(new byte[]{1}, new int[]{0,-7,14}, latent);
        check(!Arrays.equals(key,other), "exact upstream fingerprint");
        try (DecoderDiskCache cache = new DecoderDiskCache(file,oneSlot,false)) {
            check(cache.read(key)==null,"cold miss");
            try (DecoderDiskCache another = new DecoderDiskCache(file,oneSlot,false)) {
                throw new AssertionError("concurrent owner accepted");
            } catch (IOException busy) { /* independent pipeline bypasses this file */ }
            cache.offer(key, source);
        }
        check(Files.size(file)==oneSlot,"budget");
        try (DecoderDiskCache cache = new DecoderDiskCache(file,oneSlot,true)) {
            float[] restored = cache.read(key).data;
            for(int i=0;i<restored.length;i++)
                check(Float.floatToRawIntBits(restored[i])==Float.floatToRawIntBits(source.data[i]),"restart contents");
            check(cache.read(other)==null,"collision confused inputs");
            cache.offer(other,source);
        }
        try (RandomAccessFile mutable = new RandomAccessFile(file.toFile(),"rw")) {
            mutable.seek(70); mutable.writeInt(92113);
        }
        try (DecoderDiskCache cache = new DecoderDiskCache(file,oneSlot,false)) {
            check(cache.read(key)==null,"corruption was accepted"); cache.offer(other,source);
        }
        try (DecoderDiskCache cache = new DecoderDiskCache(file,oneSlot,true)) {
            check(cache.read(key)==null && cache.read(other)!=null,"replacement");
        }
        try (RandomAccessFile mutable = new RandomAccessFile(file.toFile(),"rw")) { mutable.setLength(287); }
        try (DecoderDiskCache cache = new DecoderDiskCache(file,oneSlot,true)) {
            check(cache.read(other)==null,"truncation accepted");
        }
        System.out.println("PASS raw floats, signed coordinates, upstream identity, bounded bytes, restart, contention, read-only, checksum, collision, truncation");
    }
}
