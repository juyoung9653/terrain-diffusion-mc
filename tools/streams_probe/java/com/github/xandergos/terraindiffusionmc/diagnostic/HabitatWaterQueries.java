package com.github.xandergos.terraindiffusionmc.diagnostic;

/** A single surface pass owns this plan. Nothing survives a failed or nested pass. */
public interface HabitatWaterQueries {
    void tdProbe$watchWaterQueries();
    int tdProbe$waterQueries();
}
