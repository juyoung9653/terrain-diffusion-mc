import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;

import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Height and locality invariants only. The route simulator checks wetting separately. */
public final class ValleyBanksTest {
    private static final int W=96,H=64;

    private static void require(boolean ok,String why) {
        if(!ok) throw new AssertionError(why);
    }
    private static int dryTop(OrogenyWaterTile t,short[][] g,int x,int z) {
        return t.surfaceY[z][x]==NONE?g[z][x]:t.surfaceY[z][x];
    }
    public static void main(String[] args) {
        for(int width:new int[]{3,5,7})for(int id=0;id<4;id++){
            String name=new String[]{"level","banks","drop","bend"}[id];
            OrogenyWaterTile t=new OrogenyWaterTile(300,-800,W,H);
            short[][] g=new short[H][W];
            int[] mid=new int[W];
            for(int x=0;x<W;x++){
                int water=id<2?84:88-x/15;
                mid[x]=id==3?32+(int)Math.round(Math.sin(.107*x)*9):32;
                for(int z=0;z<H;z++){
                    int dz=z-mid[x];
                    int raw=water;
                    if(id==1)raw=(z>=32?6:-6)+water;
                    if(id==3)raw+=(int)Math.round(2*Math.sin(.27*x+.3*z)+2*Math.sin(.12*x-.32*z));
                    g[z][x]=(short)raw;
                    if(Math.abs(dz)>width/2)continue;
                    t.waterY[z][x]=(short)water;t.surfaceY[z][x]=(short)(water-3);
                    t.channelWidth[z][x]=width; t.downstreamX[z][x]=1;
                }
            }
            int check=Arrays.deepHashCode(g), wet=Arrays.deepHashCode(t.waterY);
            t.isLake[1][1]=true; t.surfaceY[1][1]=37;
            int protectedZ=mid[8]+width/2+2;
            t.nearMouth[protectedZ][8]=true;
            ValleyBanks.blend(t,g);
            require(t.surfaceY[1][1]==37 && t.surfaceY[protectedZ][8]==NONE,"protected terrain");
            require(wet==Arrays.deepHashCode(t.waterY)&&check==Arrays.deepHashCode(g),"mutated source");
            int cuts=0,fills=0,steps=0;
            for(int z=0;z<H;z++)for(int x=0;x<W;x++){
                if(t.isLake[z][x]||t.nearMouth[z][x])continue;
                if(t.waterY[z][x]!=NONE) {
                    require(t.surfaceY[z][x]==t.waterY[z][x]-3,"wet bed changed");
                    continue;
                }
                int y=dryTop(t,g,x,z);
                cuts+=Math.max(0,g[z][x]-y);fills+=Math.max(0,y-g[z][x]);
                if(y!=g[z][x]){
                    boolean local=false;
                    for(int xx=Math.max(0,x-6);xx<=Math.min(W-1,x+6);xx++)
                        if(Math.hypot(xx-x,Math.max(0,Math.abs(z-mid[xx])-width/2))<=6)local=true;
                    require(local,"nonlocal edit");
                }
                if(Math.abs(z-mid[x])==width/2+1)
                    require(y>=t.waterY[mid[x]][x],"open riverbank");
                if(id==2&&Math.abs(z-mid[x])==width/2+1)
                    require(y==t.waterY[32][Math.max(0,x-6)],"wrong high-water reach");
                for(int[] d:new int[][]{{1,0},{0,1}}){
                    int xx=x+d[0],zz=z+d[1];
                    if(xx==W||zz==H||t.waterY[zz][xx]!=NONE||t.nearMouth[zz][xx]||t.isLake[zz][xx])continue;
                    int delta=Math.abs(dryTop(t,g,xx,zz)-y);
                    if(delta>1 && delta>Math.abs(g[zz][xx]-g[z][x])) steps++;
                }
            }
            if(id==0)require(cuts+fills==0,"level bank edited");
            require(steps==0,"introduced a new steep step on dry land");
            int checksum=Arrays.deepHashCode(t.surfaceY);
            ValleyBanks.blend(t,g);
            require(checksum==Arrays.deepHashCode(t.surfaceY),"non-idempotent");
            System.out.printf("%s width=%d cut=%d fill=%d newSteps=%d%n",name,width,cuts,fills,steps);
        }
    }
}
