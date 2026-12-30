import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import java.util.Arrays;

/** Offline only. The supplied east-flowing route owns every wet column. */
public final class ValleyBanks {
    private static final int NONE = OrogenyWaterTile.NONE;
    private static final int[] DX = {-1,1,0,0}, DZ = {0,0,-1,1};
    private static final int RADIUS = 5; // plus the first dry column
    private ValleyBanks() {}

    public static void blend(OrogenyWaterTile t, short[][] ground) {
        int w=t.width, h=t.height, n=w*h;
        int[] crest=waterReach(t);
        int[] lo=new int[n], hi=new int[n], lip=new int[n], target=new int[n];
        Arrays.fill(lo, Integer.MIN_VALUE);
        Arrays.fill(hi, Integer.MAX_VALUE);
        Arrays.fill(lip, NONE);
        // Observe both banks before editing. A bend's inner shore can spread more gently.
        int[] first=new int[w],last=new int[w];
        Arrays.fill(first,h);
        Arrays.fill(last,-1);
        for(int z=0;z<h;z++)for(int x=0;x<w;x++)if(wet(t,x,z)){
            first[x]=Math.min(first[x],z);
            last[x]=Math.max(last[x],z);
        }
        for(int x=0;x<w;x++)for(int z=0;z<h;z++){
            if(!dry(t,x,z))continue;
            int i=z*w+x, source=NONE, required=NONE, dx=0,dz=0;
            for(int d=0;d<4;d++){
                int xx=x+DX[d], zz=z+DZ[d];
                if(!wet(t,xx,zz))continue;
                source=Math.max(source,t.waterY[zz][xx]);
                required=Math.max(required,crest[zz*w+xx]);
                dx-=DX[d];dz-=DZ[d];
            }
            if(required==NONE)continue;
            int raw=ground[z][x];
            int width=Math.max(1,last[x]-first[x]+1);
            double curve=bend(first,last,x,z);
            double ripple=contour(t.minX+x,t.minZ+z);
            // Keep the native relief whenever it already meets both height constraints.
            int cap=source+1;
            if(raw>cap && curve+.65*ripple>.82)cap=source;
            int edge=Math.max(required,Math.min(raw,cap));
            lip[i]=edge;
            if(edge==raw)continue;
            double reach=Math.clamp(.74+Math.abs(edge-raw)+Math.sqrt(width)*.13
                    +curve*.6+ripple*.65,1.5,RADIUS+.5);
            for(int a=-RADIUS;a<=RADIUS;a++)for(int b=-RADIUS;b<=RADIUS;b++){
                int xx=x+b, zz=z+a;
                if((a==0&&b==0) || b*dx+a*dz<0 || !dry(t,xx,zz))continue;
                double r=Math.hypot(a,b);
                if(r>=reach || r>RADIUS)continue;
                double u=r/reach;
                double weight=1-u*u*(3-2*u);
                int j=zz*w+xx, original=ground[zz][xx];
                int delta=(int)Math.round((edge-original)*weight);
                // The rounded falloff adapts to native ridges and hollows, not a constant pad.
                int allowance=(int)Math.ceil(r);
                if(edge>raw && original<edge)
                    lo[j]=Math.max(lo[j],Math.max(edge-allowance,original+delta));
                if(edge<raw && original>edge)
                    hi[j]=Math.min(hi[j],Math.min(edge+allowance,original+delta));
            }
        }
        for(int i=0;i<n;i++){
            int original=ground[i/w][i%w];
            target[i]=lip[i]!=NONE?lip[i]:Math.max(lo[i],Math.min(original,hi[i]));
        }
        limitSteps(t,ground,lip,target,lo,hi);
        for(int z=0;z<h;z++)for(int x=0;x<w;x++){
            if(!dry(t,x,z))continue;
            int value=target[z*w+x];
            if(value!=ground[z][x])t.surfaceY[z][x]=(short)value;
        }
    }

    // Propagate the fixed shoreline and the untouched rim back into the blended strip.
    // A natural cliff may remain, but an adjustment may not make that cliff steeper.
    private static void limitSteps(OrogenyWaterTile t,short[][] g,int[] lip,int[] y,int[] lo,int[] hi){
        int w=t.width,n=w*t.height;
        int[] distance=new int[n], queue=new int[n];
        Arrays.fill(distance,-1);
        int end=0;
        for(int i=0;i<n;i++)if(lip[i]!=NONE){
            distance[i]=0;
            queue[end++]=i;
        }
        for(int k=0;k<end;k++){
            int i=queue[k];
            if(distance[i]>=RADIUS)continue;
            for(int d=0;d<4;d++){
                int x=i%w+DX[d],z=i/w+DZ[d],j=z*w+x;
                if(!dry(t,x,z)||distance[j]>=0)continue;
                distance[j]=distance[i]+1;
                queue[end++]=j;
            }
        }
        for(int i=0;i<n;i++){
            if(distance[i]<0)y[i]=g[i/w][i%w];
            lo[i]=distance[i]>0?Short.MIN_VALUE:y[i];
            hi[i]=distance[i]>0?Short.MAX_VALUE:y[i];
        }
        for(int pass=0;pass<=RADIUS;pass++){
            for(int k=0;k<end;k++){
                int i=queue[k];
                if(distance[i]==0)continue;
                int x=i%w,z=i/w;
                for(int d=0;d<4;d++){
                    int xx=x+DX[d],zz=z+DZ[d],j=zz*w+xx;
                    if(!dry(t,xx,zz))continue;
                    int grade=Math.max(1,Math.abs(g[z][x]-g[zz][xx]));
                    lo[i]=Math.max(lo[i],lo[j]-grade);
                    hi[i]=Math.min(hi[i],hi[j]+grade);
                }
                y[i]=Math.max(lo[i],Math.min(hi[i],y[i]));
            }
        }
        // With the fixed interval known, resolve any leftover two-block steps
        // between interpolated columns by relaxing towards their original ground.
        for(int pass=0;pass<=RADIUS;pass++){
            boolean changed=false;
            for(int k=0;k<end;k++){
                int i=queue[k];
                int x=i%w,z=i/w;
                for(int d=1;d<4;d+=2){
                    int xx=x+DX[d],zz=z+DZ[d],j=zz*w+xx;
                    if(!dry(t,xx,zz)||distance[j]<0)continue;
                    int grade=Math.max(1,Math.abs(g[z][x]-g[zz][xx]));
                    int below=y[i]<y[j]?i:j,above=below==i?j:i;
                    int gap=y[above]-y[below]-grade;
                    if(gap<=0)continue;
                    int add=Math.max(0,Math.min(Math.min(hi[below],g[below/w][below%w])-y[below],gap));
                    int cut=Math.max(0,Math.min(y[above]-Math.max(lo[above],g[above/w][above%w]),gap-add));
                    y[below]+=add;
                    y[above]-=cut;
                    changed|=add+cut>0;
                }
            }
            if(!changed)break;
        }
    }

    // Only connected sources can push high water along this channel. The seventh
    // horizontal step must still reach the dry bank. Falling water first flows down.
    private static int[] waterReach(OrogenyWaterTile t) {
        int w=t.width,h=t.height;
        int[] current=new int[w*h],next=new int[w*h];
        for(int z=0;z<h;z++)for(int x=0;x<w;x++)current[z*w+x]=t.waterY[z][x];
        for(int step=0;step<6;step++){
            for(int z=0;z<h;z++)for(int x=0;x<w;x++){
                if(!wet(t,x,z))continue;
                int i=z*w+x,level=current[i];
                for(int k=0;k<4;k++){
                    int xx=x+DX[k],zz=z+DZ[k];
                    if(wet(t,xx,zz))level=Math.max(level,current[zz*w+xx]);
                }
                next[i]=Math.min(level,t.waterY[z][x]+1);
            }
            int[] temp=current;current=next;next=temp;
        }
        return current;
    }

    private static double bend(int[] first,int[] last,int x,int z){
        int a=Math.max(x-4,0), b=Math.min(x+4,last.length-1);
        if(last[a]<0||last[x]<0||last[b]<0||a==x||b==x)return 0;
        double center=(first[x]+last[x])*.5;
        double left=(first[a]+last[a])*.5,right=(first[b]+last[b])*.5;
        double turn=(right-center)/(b-x)-(center-left)/(x-a);
        return Math.clamp(turn*Math.signum(z-center),-1.0,1.0);
    }

    private static double contour(int x,int z){
        return Math.sin(x*.17+Math.sin(z*.19))*Math.cos(z*.22+Math.sin(x*.11));
    }
    private static boolean inside(OrogenyWaterTile t,int x,int z){
        return x>=0&&z>=0&&x<t.width&&z<t.height;
    }
    private static boolean wet(OrogenyWaterTile t,int x,int z){
        return inside(t,x,z)&&t.waterY[z][x]!=NONE&&!t.isLake[z][x];
    }
    private static boolean dry(OrogenyWaterTile t,int x,int z){
        return inside(t,x,z)&&t.waterY[z][x]==NONE&&!t.isLake[z][x]
                &&!t.nearMouth[z][x]&&!t.coastalLink[z][x];
    }
}
