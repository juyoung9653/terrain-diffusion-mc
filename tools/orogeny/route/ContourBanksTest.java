import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import java.util.Arrays;
import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/** Isolated checks for earthwork, retained relief, curvature and immutable inputs. */
public final class ContourBanksTest {
    static final int W=44,H=31;
    static final int MID=15;
    static void check(boolean ok,String message) {
        if(!ok)throw new AssertionError(message);
    }
    static short[][] copy(short[][] a){
        return Arrays.stream(a).map(short[]::clone).toArray(short[][]::new);
    }
    static int mid(int x,boolean bend) {
        return bend?MID+Math.max(0,5-Math.abs(x-22)):MID;
    }
    static void checkScene(int radius,int kind){
        OrogenyWaterTile t=new OrogenyWaterTile(-22,-15,W,H);
        short[][] g=new short[H][W];
        boolean curved=kind==3;
        for(int x=0;x<W;x++){
            int y=kind==2&&x>=20?79:80;
            int c=mid(x,curved);
            for(int z=0;z<H;z++){
                g[z][x]=(short)(curved?82:y);
                if(Math.abs(z-c)>radius)continue;
                t.surfaceY[z][x]=(short)(y-3);
                t.waterY[z][x]=(short)y;
                t.channelWidth[z][x]=2*radius+1;
                t.downstreamX[z][x]=1;
            }
        }
        if(kind==1)g[MID+radius+1][18]=79;
        t.isLake[1][1]=true;
        t.surfaceY[1][1]=76;
        t.nearMouth[2][1]=true;
        t.coastalLink[2][2]=true;
        short[][] raw=copy(g),source=copy(t.waterY),before=copy(t.surfaceY);
        ContourBanks.blend(t,g);
        check(Arrays.deepEquals(raw,g)&&Arrays.deepEquals(source,t.waterY),"input height or water moved");
        int changed=0;
        for(int x=0;x<W;x++)for(int z=0;z<H;z++){
            if(t.waterY[z][x]!=NONE||t.isLake[z][x]||t.nearMouth[z][x]||t.coastalLink[z][x]){
                check(before[z][x]==t.surfaceY[z][x],"protected cell moved");
                continue;
            }
            if(t.surfaceY[z][x]!=NONE)changed++;
        }
        if(kind==0)check(changed==0,"healthy level banks");
        if(kind==1)check(changed==1&&t.surfaceY[MID+radius+1][18]==80,"single-cell notch should stay local");
        if(kind==2)check(changed<12,"unnecessary six-column shelf on both banks");
        if(kind==3) {
            int c=mid(22,true);
            check(t.surfaceY[c-radius-1][22]==81 && t.surfaceY[c+radius+1][22]==81,
                    "first dry cell should be at most one higher than the water");
            check(t.surfaceY[c-radius-2][22]==81,"bend inside should grade more gently");
            check(t.surfaceY[c+radius+2][22]==NONE,"bend outside should retain natural relief");
        }
        short[][] first=copy(t.surfaceY);
        ContourBanks.blend(t,g);
        check(Arrays.deepEquals(first,t.surfaceY),"repeat changed result");
        System.out.printf("width=%d terrain=%d changed=%d%n",2*radius+1,kind,changed);
    }
    public static void main(String[] args){
        for(int radius=1;radius<=3;radius++)for(int kind=0;kind<=3;kind++)checkScene(radius,kind);
    }
}
