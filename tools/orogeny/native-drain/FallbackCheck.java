package com.github.xandergos.terraindiffusionmc.hydrology;

public final class FallbackCheck {
    public static void main(String[] args) throws Exception {
        try {
            var plane=DrainCheck.Terrain.create(60,61,0,new java.util.Random(97138L));
            plane.check(true,true,true,0);
            var cl=Class.forName(DrainageNetwork.class.getName()+"$NativeFacets");
            var enabled=cl.getDeclaredField("enabled");
            enabled.setAccessible(true);
            if(enabled.getBoolean(null)) throw new AssertionError("expected Java fallback");
            if(args[0].equals("fatal")) throw new AssertionError("swallowed fatal error");
        } catch (AssertionError e) {
            if (!args[0].equals("fatal") || !"test-native-error".equals(e.getMessage())) throw e;
        }
        System.out.println("PASS "+args[0]);
    }
}
