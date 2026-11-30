import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorSpecies;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Isolated Java 21 Vector API comparison. The mod itself uses the ordinary JVM. */
public final class LatentVectorBenchmark {
    private static final VectorSpecies<Float> LANES = FloatVector.SPECIES_PREFERRED;
    private static final float COS = (float)Math.cos(.61072594f), SIN = (float)Math.sin(.61072594f);
    private static volatile float sample;

    static void scalar(float[] x, float[] pred, float[] w, float[] out, int i) {
        for (; i < out.length; i++)
            out[i] = ((COS * x[i] - SIN * .5f * -pred[i]) / .5f) * w[i];
    }
    static void vector(float[] x, float[] pred, float[] w, float[] out) {
        int end = LANES.loopBound(out.length);
        for (int i = 0; i < end; i += LANES.length()) {
            FloatVector a = FloatVector.fromArray(LANES, x, i).mul(COS);
            FloatVector b = FloatVector.fromArray(LANES, pred, i).neg().mul(SIN * .5f);
            a.sub(b).div(.5f).mul(FloatVector.fromArray(LANES,w,i)).intoArray(out,i);
        }
        scalar(x, pred, w, out, end);
    }
    private static long run(boolean useVector, float[] x, float[] pred, float[] w, float[] out) {
        long start = System.nanoTime();
        for (int iteration=0; iteration<1500; iteration++) {
            if (useVector) vector(x,pred,w,out); else scalar(x,pred,w,out,0);
            sample = out[(iteration * 83) % out.length];
        }
        return System.nanoTime()-start;
    }
    public static void main(String[] args) throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of(args[0]));
        var input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        int count=64*64*5+3;
        float[] x=new float[count], pred=new float[count], w=new float[count];
        input.get(x).get(pred);
        for(int i=0;i<count;i++) w[i]=Math.max(.001f,Math.abs(input.get()));
        x[0]=-0f; pred[1]=Float.POSITIVE_INFINITY; x[2]=Float.intBitsToFloat(0x7fc12345);
        float[] reference=new float[count], candidate=new float[count];
        scalar(x,pred,w,reference,0); vector(x,pred,w,candidate);
        int differences=0;
        for(int i=0;i<count;i++) if(Float.floatToRawIntBits(reference[i])!=Float.floatToRawIntBits(candidate[i])) differences++;
        run(false,x,pred,w,reference);run(true,x,pred,w,candidate);
        long[] times = {run(false,x,pred,w,reference),run(true,x,pred,w,candidate),
                run(true,x,pred,w,candidate),run(false,x,pred,w,reference)};
        System.out.println("lanes="+LANES.length()+" elements="+count+" differingRawBits="+differences+" ABBA-ns="+Arrays.toString(times));
        if(differences!=0) throw new AssertionError("Vector and scalar output differ");
    }
}
