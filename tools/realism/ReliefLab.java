package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.Input;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain.Settings;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.*;
import java.nio.file.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import com.google.gson.Gson;

/** Production native height data before block scaling. Never touches a player save. */
public final class ReliefLab {
    private static final Gson JSON = new Gson();
    private static void write(Path out, Input t, float[] previous) throws IOException {
        try (var s = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out, StandardOpenOption.CREATE_NEW)))) {
            s.writeInt(0x54445231);
            s.writeLong(t.seed()); s.writeInt(t.x0()); s.writeInt(t.z0());
            s.writeInt(t.width()); s.writeInt(t.height()); s.writeInt(RealisticTerrain.HALO);
            s.writeFloat(t.metersPerPixel());
            for (var a : List.of(t.elevation(), t.temperature(), t.precipitation(), previous))
                for (float f : a) s.writeFloat(f);
        }
    }

    private static float[] floats(DataInputStream s, int size) throws IOException {
        float[] result = new float[size];
        for (int i = 0; i < size; i++) {
            result[i] = s.readFloat();
            if (!Float.isFinite(result[i])) throw new IOException("Non-finite data");
        }
        return result;
    }

    private static Settings parse(String values) {
        var a = values.split(",", -1);
        if (a.length != 6) throw new IllegalArgumentException();
        float[] f = new float[6];
        for (int i = 0; i < 6; i++) {
            f[i] = Float.parseFloat(a[i]);
            if (!(f[i] >= 0 && f[i] <= 2)) throw new IllegalArgumentException();
        }
        return new Settings(f[0], f[1], f[2], f[3], f[4], f[5]);
    }

    private static String encode(float[] f) {
        var b = ByteBuffer.allocate(f.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : f) {
            if (!Float.isFinite(value)) throw new IllegalStateException("Non-finite terrain");
            b.putFloat(value);
        }
        return Base64.getEncoder().encodeToString(b.array());
    }

    private record Metrics(float maxChange, double rmsChange, double rmsSlope, int changed, int coastCrossings) {}
    private static Metrics compare(Input t, float[] base, float[] result) {
        float max = 0; double squared = 0, slope = 0; int changed = 0, coast = 0;
        for (int i=0; i<result.length; i++) {
            float diff = Math.abs(result[i] - base[i]);
            if (!Float.isFinite(diff)) throw new IllegalStateException("non-finite delta");
            if (diff > 0) changed++;
            if ((base[i] < 0) != (result[i] < 0)) coast++;
            squared += diff * diff;
            max = Math.max(max,diff);
            if (i >= t.width() && i%t.width()!=0) {
                double dx = (result[i] - result[i-1])/t.metersPerPixel();
                double dz = (result[i] - result[i-t.width()])/t.metersPerPixel();
                slope += dx*dx + dz*dz;
            }
        }
        return new Metrics(max,Math.sqrt(squared/base.length),
                Math.sqrt(slope/((t.width()-1)*(t.height()-1))),changed,coast);
    }

    private record Trial(Settings settings, Metrics metrics, double ms) {}
    private static List<Trial> sweep(Input t, float[] base, int count) throws Exception {
        // Stratify every input independently. Render first, roughest and smoothest
        // candidates for inspection. Slope is a diagnostic, never a beauty score.
        Random rng = new Random(t.seed());
        float[][] delta = new float[count][6];
        for (int d=0; d<6; d++) {
            var vals = new ArrayList<Float>();
            for (int k=0;k<count;k++) vals.add(.5f + (k+.5f)/count);
            Collections.shuffle(vals,rng);
            for (int k=0;k<count;k++) delta[k][d] = vals.get(k);
        }
        try (var pool=Executors.newFixedThreadPool(Math.min(4, Runtime.getRuntime().availableProcessors()))) {
            List<Future<Trial>> jobs=new ArrayList<>();
            for (var f:delta) jobs.add(pool.submit(() -> {
                var candidate=new Settings(f[0],f[1],f[2],f[3],f[4],f[5]);
                long start=System.nanoTime();
                var stats=compare(t,base,t.apply(candidate));
                return new Trial(candidate,stats,(System.nanoTime()-start)/1e6);
            }));
            List<Trial> results=new ArrayList<>();
            for (var job:jobs) results.add(job.get());
            results.sort(Comparator.comparingDouble(a -> a.metrics.rmsSlope));
            return results;
        }
    }

    public static void main(String[] args) throws Exception {
        Path path=Path.of(args[1]);
        if (args[0].equals("capture")) {
            long seed=Long.parseLong(args[2]); int x=Integer.parseInt(args[3]), z=Integer.parseInt(args[4]);
            int side=Integer.parseInt(args[5]);
            Input t;
            try (var pipeline=new WorldPipeline(seed,3)) {
                t=pipeline.realismInput(z,x,z+side,x+side);
                float[] full=pipeline.get(z,x,z+side,x+side,false)[0];
                if (!Arrays.equals(t.apply(Settings.DEFAULT),full)) throw new AssertionError("not production path");
                for (int offset : new int[]{0,side/2}) {
                    int w=side/2;
                    var partial=pipeline.getElevationCrop(z,x,z+side,x+side,z,x+offset,z+side,x+offset+w);
                    for (int i=0;i<partial.length;i++) if (partial[i] != full[i/w*side+offset+i%w])
                        throw new AssertionError("native seam at "+i+" delta="+(partial[i]-full[i/w*side+offset+i%w]));
                }
            }
            try (var old=new WorldPipeline(seed,2)) {
                write(path,t,old.get(z,x,z+side,x+side,false)[0]);
                System.out.println("capture "+OnnxModel.getResolvedInferenceProvider()+" "+path);
            }
            return;
        }
        Input t; float[] previous;
        try (var s=new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (s.readInt()!=0x54445231) throw new IOException("Unknown input");
            long seed=s.readLong();
            int x=s.readInt(),z=s.readInt(),w=s.readInt(),h=s.readInt(),halo=s.readInt();
            if (w<2||h<2||w>2048||h>2048||halo!=RealisticTerrain.HALO) throw new IOException("Invalid shape");
            int length=(w+2*halo)*(h+2*halo);
            t=new Input(seed,x,z,w,h,s.readFloat(),floats(s,length),floats(s,length),floats(s,length));
            previous=floats(s,w*h);
            if(s.read()!=-1) throw new IOException("Trailing data");
        }
        Path dir=Path.of(args[2]); Files.createDirectories(dir);
        float[] base=t.original();
        long start=System.nanoTime();
        var budget=t.applyWithBudget(Settings.DEFAULT);
        var result=budget.elevation();
        double cold=(System.nanoTime()-start)/1e6;
        var stats=compare(t,base,result);
        if(!Arrays.equals(t.apply(new Settings(0,0,0,0,0,0)),base)) throw new AssertionError("zero controls");
        long sweepStart=System.nanoTime();
        var trials=sweep(t,base,Integer.parseInt(args[4]));
        if (!Arrays.equals(result,t.apply(Settings.DEFAULT))) throw new AssertionError("state leaked");
        var report=new LinkedHashMap<String,Object>();
        report.put("seed",Long.toString(t.seed())); report.put("x",t.x0()); report.put("z",t.z0());
        report.put("w",t.width()); report.put("h",t.height()); report.put("resolution",t.metersPerPixel());
        report.put("depositedM3",budget.depositedCubicMeters());
        report.put("exportedM3",budget.exportedCubicMeters());
        report.put("nativeDelta",stats); report.put("coldMs",cold);
        report.put("sweepMs",(System.nanoTime()-sweepStart)/1e6); report.put("trials",trials);
        Files.writeString(dir.resolve("summary.json"),JSON.toJson(report));
        System.out.println(stats+" replay ms="+cold+" sweep ms="+report.get("sweepMs"));
        report.put("original",encode(base)); report.put("current",encode(result)); report.put("old",encode(previous));
        if(!trials.isEmpty()){
            report.put("soft",encode(t.apply(trials.getFirst().settings)));
            report.put("rugged",encode(t.apply(trials.getLast().settings)));
        }
        boolean live=Boolean.parseBoolean(args[5]);
        String key=UUID.randomUUID().toString();
        String html=Files.readString(Path.of(args[3])).replace("__DATA__",JSON.toJson(report));
        Files.writeString(dir.resolve("relief.html"),html.replace("__KEY__",""));
        if(!live) return;
        var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        byte[] page=html.replace("__KEY__",key).getBytes(StandardCharsets.UTF_8);
        http.createContext("/"+key+"/", ex -> {
            try(ex) {
                byte[] body;
                if(!"GET".equals(ex.getRequestMethod())) {ex.sendResponseHeaders(405,-1);return;}
                var q=ex.getRequestURI().getQuery();
                if(q==null) {
                    body=page;
                    ex.getResponseHeaders().set("Content-Type","text/html; charset=UTF-8");
                } else {
                    Settings settings;
                    try { settings=parse(q); } catch(IllegalArgumentException invalid) { ex.sendResponseHeaders(400,-1);return; }
                    body=encode(t.apply(settings)).getBytes(StandardCharsets.US_ASCII);
                }
                ex.getResponseHeaders().set("Cache-Control","no-store");
                ex.sendResponseHeaders(200,body.length);
                ex.getResponseBody().write(body);
            }
        });
        http.start();
        System.out.println("http://127.0.0.1:"+http.getAddress().getPort()+"/"+key+"/");
        int seconds=Integer.parseInt(args[6]);
        if(seconds>0) {
            try { TimeUnit.SECONDS.sleep(seconds); }
            finally { http.stop(0); }
        }
    }
}
