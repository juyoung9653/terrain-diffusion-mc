package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
import com.google.gson.Gson;

/** Compare identical windows at the coarse-conditioning and the decoded stages.
 * All binary files use row-major, big-endian floats in native model coordinates. */
public final class RangeSurvey {
    private record Window(String name, int x, int z, int size) { }
    private record Plan(long seed, int[] profiles, Window[] coarse, Window[] terrain, boolean seams) {}
    private static void dump(Path path, float[]... fields) throws IOException {
        try (var s = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)))) {
            for (var a: fields) for (float f : a) {
                if (!Float.isFinite(f)) throw new IOException("Non-finite data in "+path);
                s.writeFloat(f);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        var plan = new Gson().fromJson(Files.readString(dir.resolve("plan.json")),Plan.class);
        try (var models = new PipelineModels()) {
            for (int profile:plan.profiles) try (var pipeline=new WorldPipeline(plan.seed, models, profile)) {
                for (var site: plan.coarse) {
                    int w = site.size, plane = w*w;
                    var raw=pipeline.coarse.getSlice(new int[]{0,site.z,site.x},new int[]{7,site.z+w,site.x+w}).data;
                    float[][] out = new float[4][plane];
                    for (int k=0;k<plane;k++) {
                        float weight=raw[6*plane+k];
                        if (weight<=1e-6f) throw new AssertionError("no coarse weight");
                        for (int c=0;c<2;c++) {
                            float v=raw[c*plane+k]/weight;
                            out[c][k]=v*Math.abs(v);
                        }
                        out[2][k]=raw[2*plane+k]/weight;
                        out[3][k]=raw[4*plane+k]/weight;
                    }
                    dump(dir.resolve(site.name+"-"+profile+".f32"), out);
                    System.out.println("coarse "+site.name+" "+profile);
                }
                for (var site:plan.terrain) {
                    int w=site.size, z=site.z, x=site.x;
                    long start=System.nanoTime();
                    float[] surface=pipeline.get(z,x,z+w,x+w,false)[0];
                    dump(dir.resolve(site.name+"-"+profile+".f32"), surface);
                    if (profile==3) {
                        var in=pipeline.realismInput(z,x,z+w,x+w);
                        if (!Arrays.equals(surface,in.apply(RealisticTerrain.Settings.DEFAULT)))
                            throw new AssertionError("production path mismatch: "+site.name);
                        dump(dir.resolve(site.name+"-input.f32"),in.elevation(),in.temperature(),in.precipitation());
                        if (plan.seams) {
                            int split=w/2+3;
                            for (int off : new int[]{0,split}) {
                                int n=off==0 ? split : w-off;
                                var part=pipeline.getElevationCrop(z,x,z+w,x+w,z,x+off,z+w,x+off+n);
                                for (int k=0;k<part.length;k++) if (part[k]!=surface[k/n*w+off+k%n])
                                    throw new AssertionError("X seam at "+site.name+" "+off+" "+k);
                            }
                            var r=pipeline.riverInputs().getElevationCrop(z,x,z+w,x+w,z+5,x+13,z+w-7,x+w-9);
                            for (int k=0;k<r.length;k++) if (r[k]!=surface[(k/(w-22)+5)*w+13+k%(w-22)])
                                throw new AssertionError("river source differs at "+site.name+" "+k);
                        }
                    }
                    System.out.printf("native %s %d %.2fs%n",site.name,profile,(System.nanoTime()-start)*1e-9);
                }
            }
            System.out.println("inference memory " + models.memoryPlan());
            System.out.println("backend "+OnnxModel.getResolvedInferenceProvider()+" native meters="+WorldPipelineModelConfig.nativeResolution()+" halo="+RealisticTerrain.HALO);
        }
    }
}
