package com.github.xandergos.terraindiffusionmc.compat.streams;

import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class NativeBankGeometryTest {
    static int lake(int x, int z) {
        if (x*x + (z-4)*(z-4) <= 25) return 89;
        if ((x-8)*(x-8) + (z-2)*(z-2) <= 16) return 136;
        return LakeShoreField.DRY;
    }

    static void check(boolean condition) { if (!condition) throw new AssertionError(); }

    static void checkLake(int ox, int oz) {
        int side = 26, radius = 4, halo = 5;
        int[] raster = new int[side*side];
        for (int z=0; z<side; z++) for (int x=0; x<side; x++) raster[z*side+x] = lake(ox+x, oz+z);
        var field = new LakeShoreField(side, raster);
        for (int z=halo; z<side-halo; z++) for (int x=halo; x<side-halo; x++) {
            boolean inside = raster[z*side+x] != LakeShoreField.DRY;
            double nearest = Double.POSITIVE_INFINITY;
            int owner = LakeShoreField.DRY;
            for (int b=0; b<side; b++) for (int a=0; a<side; a++) {
                int height = raster[b*side+a];
                if ((height != LakeShoreField.DRY) == inside) continue;
                double d = Math.hypot(x-a, z-b)-.5;
                if (d < nearest) { nearest = d; owner = height; }
            }
            var sample = field.sample(x, z, radius);
            if (nearest>radius) check(sample==null);
            else {
                check(sample.waterY() == (inside ? raster[z*side+x] : owner));
                check(sample.signedDistance() == (inside ? -nearest : nearest));
            }
        }
    }

    static void archivedLake(Path csv) throws Exception {
        var levels = new HashMap<Long,Integer>();
        int x0=Integer.MAX_VALUE, z0=Integer.MAX_VALUE, x1=Integer.MIN_VALUE, z1=Integer.MIN_VALUE;
        var lines=Files.readAllLines(csv);
        var names=Arrays.asList(lines.getFirst().split(","));
        for (var line : lines.subList(1,lines.size())) {
            var v=line.split(",");
            int x=Integer.parseInt(v[names.indexOf("x")]), z=Integer.parseInt(v[names.indexOf("z")]);
            int level=Boolean.parseBoolean(v[names.indexOf("lakeAt")]) ? Integer.parseInt(v[names.indexOf("lakeLevel")]) : LakeShoreField.DRY;
            levels.put(((long)x<<32)^(z&0xffffffffL),level);
            x0=Math.min(x0,x); x1=Math.max(x1,x); z0=Math.min(z0,z); z1=Math.max(z1,z);
        }
        Map<Long,LakeShoreField.Sample> reference=new HashMap<>();
        int checks=0, wet=0, dry=0;
        for (int shift=0; shift<2; shift++) {
            for (int z=z0+5-shift; z<=z1-5; z+=16) for (int x=x0+5-shift; x<=x1-5; x+=16) {
                final int side=26;
                int[] tile=new int[side*side];
                for (int dz=0; dz<side; dz++) for (int dx=0; dx<side; dx++)
                    tile[dz*side+dx]=levels.getOrDefault(((long)(x+dx-5)<<32)^((z+dz-5)&0xffffffffL),LakeShoreField.DRY);
                var field=new LakeShoreField(side,tile);
                for (int dz=0; dz<16; dz++) for (int dx=0; dx<16; dx++) {
                    int X=x+dx, Z=z+dz;
                    if (X<x0+5 || X>x1-5 || Z<z0+5 || Z>z1-5) continue;
                    long key=((long)X<<32)^(Z&0xffffffffL);
                    var sample=field.sample(dx+5,dz+5,4);
                    if (shift==0) {
                        reference.put(key,sample);
                        if (sample!=null && sample.signedDistance()<0) wet++;
                        if (sample!=null && sample.signedDistance()>0) dry++;
                    } else { check(java.util.Objects.equals(reference.get(key),sample)); checks++; }
                }
            }
        }
        check(wet>0 && dry>0 && checks==reference.size());
        System.out.printf("%d saved native lake core cells unchanged after shifting tile origin; %d inner and %d outer shore samples%n",checks,wet,dry);
    }

    public static void main(String[] args) throws Exception {
        for (int z=-17; z<=0; z++) for (int x=-17; x<=0; x++) checkLake(x,z);
        int[] dry = new int[16]; Arrays.fill(dry, LakeShoreField.DRY);
        check(new LakeShoreField(4,dry).sample(1,1,4)==null);
        ValleyCrossSection.Ground canyon=(x,z)->Math.abs(z)>5?78:70;
        check(ValleyCrossSection.width(6,0,0,1,0,70,100,100,canyon)==4.5);
        check(ValleyCrossSection.width(6,0,0,-1,0,70,100,100,canyon)==4.5);
        check(ValleyCrossSection.width(6,0,0,1,0,70,100,100,(x,z)->70)==6);
        check(ValleyCrossSection.width(6,0,0,1,0,70,0,100,canyon)==6);
        check(ValleyCrossSection.width(6,0,0,1,0,70,100,0,canyon)==6);
        check(ValleyCrossSection.width(6,0,0,1,0,70,100,100,(x,z)->z>0?90:ValleyCrossSection.MISSING)==6);
        System.out.println("82944 signed lake samples match an exact labelled reference including shifted tiles; 6 valley controls passed");
        if (args.length==1) archivedLake(Path.of(args[0]));
    }
}
