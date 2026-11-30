package com.github.xandergos.terraindiffusionmc.pipeline;

import com.google.gson.Gson;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Checks actual Java ORT output lifetime and allocation on captured, fixed-shape CUDA inputs. */
public final class DecoderHostBufferBenchmark {
    static float[] load(Path file) throws Exception {
        var buffer = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] values = new float[buffer.remaining()]; buffer.get(values); return values;
    }
    static String hash(float[] values) throws Exception {
        var bytes=ByteBuffer.allocate(values.length*4).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asFloatBuffer().put(values);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array()));
    }
    static boolean pinned(OnnxModel model) throws Exception {
        var field = OnnxModel.class.getDeclaredField("gpuSession");
        field.setAccessible(true);
        var session = field.get(model);
        var decoder = session.getClass().getDeclaredField("decoder");
        decoder.setAccessible(true);
        return decoder.get(session) != null;
    }
    public static void main(String[] args) throws Exception {
        Path capture=Path.of(args[0]), graph=Path.of(args[1]), output=Path.of(args[2]);
        List<Path> files;
        try (var paths=Files.list(capture)) { files=paths.filter(p->p.toString().endsWith(".x.bin")).sorted().toList(); }
        List<float[]> images=new ArrayList<>(), labels=new ArrayList<>();
        for(Path p:files) {
            images.add(load(p)); labels.add(load(p.resolveSibling(p.getFileName().toString().replace(".x.bin",".noise_labels.bin"))));
        }
        long[] shape={1,5,256,256};
        var allocations = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        allocations.setThreadAllocatedMemoryEnabled(true);
        Map<String,Object> receipt=new LinkedHashMap<>();
        Map<Integer,String> hashes=new LinkedHashMap<>();
        try (var a=new OnnxModel(graph,"decoder",true); var b=new OnnxModel(graph,"decoder",true)) {
            List<float[]> retained=new ArrayList<>();
            long[] times=new long[files.size()*6], allocated=new long[times.length];
            for(int k=0;k<files.size()*8;k++) {
                int i=k%files.size();
                if ((k/files.size() & 1) != 0) i=files.size()-1-i;
                var model=(k%2==0)?a:b;
                long bytes=allocations.getCurrentThreadAllocatedBytes(),start=System.nanoTime();
                float[] out=model.runModel(images.get(i),shape,labels.get(i),null,null);
                long elapsed=System.nanoTime()-start,used=allocations.getCurrentThreadAllocatedBytes()-bytes;
                if(k<files.size()) {retained.add(out); hashes.put(i,hash(out));}
                else if(!hashes.get(i).equals(hash(out))) throw new AssertionError("cross-session output changed at "+i);
                if(k>=files.size()*2){int t=k-files.size()*2; times[t]=elapsed;allocated[t]=used;}
            }
            for(int i=0;i<retained.size();i++) if(!hash(retained.get(i)).equals(hashes.get(i))) throw new AssertionError("retained output mutated");
            boolean expected=!Boolean.getBoolean("td.inference.disableDecoderBufferReuse");
            if (pinned(a)!=expected || pinned(b)!=expected) throw new AssertionError("incorrect fixed-tensor path");
            Arrays.sort(times); Arrays.sort(allocated);
            receipt.put("medianNs",times[times.length/2]); receipt.put("medianAllocatedJavaBytes",allocated[allocated.length/2]);
            receipt.put("pinned",expected); receipt.put("calls",times.length); receipt.put("hashes",hashes);
        }
        Files.writeString(output,new Gson().toJson(receipt));
    }
}
