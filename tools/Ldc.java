import org.objectweb.asm.*; import org.objectweb.asm.tree.*; import java.nio.file.*;
// 26.3 replaced "time query daytime" with timeline queries ("time query day").
public class Ldc { public static void main(String[] a) throws Exception {
  ClassNode cn=new ClassNode(); new ClassReader(Files.readAllBytes(Path.of(a[0]))).accept(cn,0); int n=0;
  for(MethodNode m: cn.methods) for(AbstractInsnNode i: m.instructions) if(i instanceof LdcInsnNode l && "time query daytime".equals(l.cst)){ l.cst="time query day"; n++; }
  if(n!=1) throw new IllegalStateException("expected 1, got "+n);
  ClassWriter cw=new ClassWriter(ClassWriter.COMPUTE_MAXS); cn.accept(cw); Files.write(Path.of(a[1]), cw.toByteArray()); System.out.println("replaced "+n); } }
