import com.github.xandergos.terraindiffusionmc.hydrology.EdgeFlowBridge;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import java.util.Arrays;

import static com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile.NONE;

/**
 * Offline contour grading for a routed reach. Wet columns never move here.
 * FHWA HEC-20, figure 3.3 motivates the gentler inner shore. Caltrans' contour
 * grading and slope rounding motivates fading edits back into native contours.
 * The reach lengths below are in blocks, not engineering design parameters.
 */
public final class ContourBanks {
    private ContourBanks() {}
    private static final int[] DX={1,-1,0,0}, DZ={0,0,1,-1};
    private static final int RIM=5;
    private static final class Reach {
        final OrogenyWaterTile t;
        final int w,h,n;
        final int[] raw,src,top,required,center,edge,bank;
        int count=0,highest=NONE;
        Reach(OrogenyWaterTile tile,short[][] g) {
            t=tile;
            w=t.width; h=t.height; n=w*h;
            raw=new int[n]; src=new int[n]; top=new int[n]; required=new int[n];
            center=new int[w]; edge=new int[n]; bank=new int[n];
            Arrays.fill(required,NONE);
            for(int x=0;x<w;x++) {
                int first=h,last=-1;
                for(int z=0;z<h;z++) {
                    int i=x+z*w;
                    src[i]=t.waterY[z][x];
                    raw[i]=src[i]==NONE?g[z][x]:t.surfaceY[z][x];
                    if(src[i]!=NONE) {
                        first=Math.min(first,z); last=z;
                        highest=Math.max(highest,src[i]);
                    }
                }
                center[x]=first<=last?first+last: -1;
            }
            for(int i=0;i<n;i++)if(dry(i)){
                for(int d=0;d<4;d++){
                    int j=adj(i,d);
                    if(j>=0 && src[j]!=NONE)required[i]=Math.max(required[i],src[j]);
                }
                if(required[i]!=NONE)bank[count++]=i;
            }
        }
        int adj(int i,int d) {
            int x=i%w+DX[d],z=i/w+DZ[d];
            return x<0||z<0||x>=w||z>=h?-1:x+w*z;
        }
        boolean dry(int i) {
            int x=i%w,z=i/w;
            return src[i]==NONE&&!t.isLake[z][x]&&!t.coastalLink[z][x]&&!t.nearMouth[z][x];
        }
        // Change in the centerline's tangent, signed toward the bank in question.
        double bend(int i) {
            int x=i%w,z=i/w,a=Math.max(0,x-4),b=Math.min(w-1,x+4);
            if(a==x||b==x||center[a]<0||center[b]<0||center[x]<0)return 0;
            double turn=(center[b]-center[x])/(2.0*(b-x))-(center[x]-center[a])/(2.0*(x-a));
            return Math.clamp(turn*Math.signum(2*z-center[x]),-1,1);
        }
        void grade() {
            System.arraycopy(raw,0,top,0,n);
            Arrays.fill(edge,NONE);
            for(int k=0;k<count;k++){
                int i=bank[k],water=required[i];
                // Keep the bank within one block of its adjacent water requirement.
                int cap=water+1;
                edge[i]=top[i]=Math.clamp(raw[i],water,cap);
            }
            // Only an edited contact may recruit the dry ground around it. Use a
            // rounded distance and the existing heights, never a fixed-width shelf.
            for(int k=0;k<count;k++) {
                int i=bank[k],delta=edge[i]-raw[i];
                if(delta==0)continue;
                int x=i%w,z=i/w;
                // Shorter on the outside of a bend, longer toward the inside.
                double reach=Math.min(RIM,Math.abs(delta)+.4+bend(i)*.65);
                for(int a=-RIM;a<=RIM;a++)for(int b=-RIM;b<=RIM;b++) {
                    int xx=x+b,zz=z+a,j=xx+zz*w;
                    if(xx<0||zz<0||xx>=w||zz>=h||!dry(j)||edge[j]!=NONE)continue;
                    double u=Math.hypot(a,b)/reach;
                    if(u>=1)continue;
                    double fade=1-u*u*(3-2*u);
                    int v=(int)Math.round(raw[j]+delta*fade);
                    if(delta>0 && raw[j]<edge[i])top[j]=Math.max(top[j],Math.min(edge[i],v));
                    if(delta<0 && raw[j]>edge[i])top[j]=Math.min(top[j],Math.max(edge[i],v));
                }
            }
            // Follow existing slopes: correct only newly introduced steep differences.
            for(int pass=0;pass<RIM;pass++){
                boolean moved=false;
                for(int i=0;i<n;i++){
                    if(top[i]==raw[i]||!dry(i))continue;
                    for(int d=0;d<4;d++){
                        int j=adj(i,d);
                        if(j<0||!dry(j)||edge[j]!=NONE)continue;
                        int step=Math.max(1,Math.abs(raw[i]-raw[j]));
                        if(top[i]>raw[i]&&top[j]<top[i]-step){
                            top[j]=top[i]-step;moved=true;
                        }
                        if(top[i]<raw[i]&&top[j]>top[i]+step){
                            top[j]=top[i]+step;moved=true;
                        }
                    }
                }
                if(!moved)break;
            }
        }
        boolean intercept() {
            var flow=new EdgeFlowBridge(w,h,top,src);
            for(int step=0;step<80;step++){
                flow.step();
                if(flow.wet()==0)continue;
                // Recompute from the original river after the first escape. Never
                // count the downstream fan as bank material that must be added.
                boolean changed=false;
                for(int k=0;k<count;k++){
                    int i=bank[k];
                    for(int y=highest;y>top[i];y--)if(flow.get(i,y)!=0){
                        required[i]=y;
                        changed=true;
                        break;
                    }
                }
                return changed;
            }
            return false;
        }
    }
    public static void blend(OrogenyWaterTile t,short[][] ground) {
        Reach r=new Reach(t,ground);
        if(r.count==0)return;
        // Every pass raises at least one previously overtopped bank contact.
        do {r.grade();} while(r.intercept());
        for(int i=0;i<r.n;i++)if(r.dry(i)&&r.top[i]!=r.raw[i])
            t.surfaceY[i/r.w][i%r.w]=(short)r.top[i];
    }
}
