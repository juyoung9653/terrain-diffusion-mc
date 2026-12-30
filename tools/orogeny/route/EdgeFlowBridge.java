package com.github.xandergos.terraindiffusionmc.hydrology;

import java.util.Arrays;

/** Five-tick sampling. Cross-check every twentieth update against the original solver. */
public final class EdgeFlowBridge {
    private final EdgeWaterSteps.Water water;
    private final BankFlowSimulation.Water baseline;
    private final int[] source;
    private int steps;
    public EdgeFlowBridge(int width,int height,int[] floor,int[] source) {
        this.source=source;
        var site=new EdgeWaterSteps.Site("edge","",width,height,0,0);
        water=new EdgeWaterSteps.Water(site,floor,source);
        baseline=new BankFlowSimulation.Water(new BankFlowSimulation.Site("edge","",width,height,0,0),floor,source);
    }
    public int get(int i,int y){return water.get(i,y);}
    public int wet(){return water.wetBanks(source);}
    public int disconnected(){return water.disconnected(source);}
    public void step(){
        water.run();
        if(++steps%20==0) {
            baseline.run();
            if(!Arrays.equals(water.cells,baseline.cells))throw new AssertionError("Different settlement at step "+steps);
        }
    }
}
