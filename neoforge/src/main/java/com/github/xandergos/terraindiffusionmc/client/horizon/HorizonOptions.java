package com.github.xandergos.terraindiffusionmc.client.horizon;

import java.util.Properties;

/** Startup options shared by early mixin selection and client event registration. */
record HorizonOptions(boolean enabled, boolean hookVoxy, boolean panorama) {
    static final HorizonOptions CURRENT = read(System.getProperties());

    static HorizonOptions read(Properties properties) {
        boolean enabled = Boolean.parseBoolean(properties.getProperty("td.realism.horizon"));
        boolean panorama = enabled && Boolean.parseBoolean(properties.getProperty("td.realism.horizon.panorama"));
        boolean hookVoxy = enabled && !panorama
                && Boolean.parseBoolean(properties.getProperty("td.realism.horizon.voxy", "true"));
        return new HorizonOptions(enabled, hookVoxy, panorama);
    }
}
