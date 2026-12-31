import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Patch the two neighbor checks in the pinned Voxy build without replacing its other local fixes. */
public final class SlabOcclusion extends ClassVisitor implements Opcodes {
    static final String QUERIES = "me/cortex/voxy/client/core/model/ModelQueries";
    private int checks;

    private SlabOcclusion(ClassWriter writer) {
        super(ASM9, writer);
    }

    @Override
    public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
        var output = super.visitMethod(access, name, desc, signature, exceptions);
        if (!name.equals("generateYZNonOpaqueOuterGeometry") || !desc.equals("(I)V")) return output;
        return new MethodVisitor(ASM9, output) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                super.visitMethodInsn(opcode, owner, name, desc, itf);
                if (opcode != INVOKESTATIC || !owner.equals(QUERIES) ||
                        !name.equals("faceOccludes") || !desc.equals("(JI)Z")) return;

                // Existing boolean: does the neighbor cover its face?
                // Also require that our own surface is close enough to the shared plane,
                // just like shouldMeshNonOpaqueBlockFace does in interior layers.
                // Pinned class locals: B (our metadata) = 18, axis = 1, side = 2.
                super.visitVarInsn(LLOAD, 18);
                super.visitVarInsn(ILOAD, 1);
                super.visitInsn(ICONST_1);
                super.visitInsn(ISHL);
                super.visitVarInsn(ILOAD, 2);
                if (++checks == 2) {
                    // The second neighbor is inside this section, on our opposite side.
                    super.visitInsn(ICONST_1);
                    super.visitInsn(IXOR);
                }
                super.visitInsn(IOR);
                super.visitMethodInsn(INVOKESTATIC, QUERIES, "faceCanBeOccluded", "(JI)Z", false);
                super.visitInsn(IAND);
            }
        };
    }

    public static void main(String[] args) throws Exception {
        var reader = new ClassReader(Files.readAllBytes(Path.of(args[0])));
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        var patch = new SlabOcclusion(writer);
        reader.accept(patch, 0);
        if (patch.checks != 2) throw new IllegalStateException("Unexpected neighbor check count: " + patch.checks);
        Files.write(Path.of(args[1]), writer.toByteArray());
    }
}
