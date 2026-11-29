import org.objectweb.asm.*; import org.objectweb.asm.tree.*; import org.objectweb.asm.tree.analysis.*; import java.nio.file.*;
// Rewrites the two 26.2 CommandSourceStack constructor calls in McpTools to the 26.3 signatures.
public class Patch {
  static final String CSS="net/minecraft/commands/CommandSourceStack";
  static final String OLD="(Lnet/minecraft/commands/CommandSource;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec2;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/permissions/PermissionSet;Ljava/lang/String;Lnet/minecraft/network/chat/Component;Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/world/entity/Entity;)V";
  static final String FOR_ENTITY="(Lnet/minecraft/commands/CommandSource;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec2;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/permissions/PermissionSet;Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/world/entity/Entity;)V";
  static final String CONSTANT="(Lnet/minecraft/commands/CommandSource;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec2;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/permissions/PermissionSet;Lnet/minecraft/network/chat/Component;Lnet/minecraft/server/MinecraftServer;)V";
  static AbstractInsnNode prev(AbstractInsnNode n){ do n=n.getPrevious(); while(n.getOpcode()<0); return n; }
  public static void main(String[] a) throws Exception {
    ClassNode cn=new ClassNode(); new ClassReader(Files.readAllBytes(Path.of(a[0]))).accept(cn,0);
    int done=0;
    for(MethodNode m: cn.methods) for(AbstractInsnNode n: m.instructions.toArray()){
      if(!(n instanceof MethodInsnNode mi) || mi.getOpcode()!=Opcodes.INVOKESPECIAL || !mi.owner.equals(CSS) || !mi.desc.equals(OLD)) continue;
      AbstractInsnNode entity=prev(mi), server=prev(entity), comp=prev(server);
      if(entity.getOpcode()==Opcodes.ACONST_NULL){
        // ..., perm, ldc "MCP", ldc "MCP", Component.literal, server, null  ->  ..., perm, Component.literal("MCP"), server
        AbstractInsnNode ldc2=prev(comp), ldc1=prev(ldc2);
        if(ldc1.getOpcode()!=Opcodes.LDC) throw new IllegalStateException("unexpected shape (const)");
        m.instructions.remove(ldc1); m.instructions.remove(entity); mi.desc=CONSTANT;
      } else {
        // ..., perm, p.getName().getString(), p.getDisplayName(), server, p  ->  ..., perm, server, p
        AbstractInsnNode disp=comp, dispLoad=prev(disp), str=prev(dispLoad), name=prev(str), nameLoad=prev(name);
        if(!(disp instanceof MethodInsnNode d && d.name.equals("getDisplayName")) || !(name instanceof MethodInsnNode nn && nn.name.equals("getName")))
          throw new IllegalStateException("unexpected shape (entity)");
        for(AbstractInsnNode r: new AbstractInsnNode[]{nameLoad,name,str,dispLoad,disp}) m.instructions.remove(r);
        mi.desc=FOR_ENTITY;
      }
      done++;
    }
    if(done!=2) throw new IllegalStateException("expected 2 call sites, patched "+done);
    for(MethodNode m: cn.methods) new Analyzer<>(new BasicVerifier()).analyze(cn.name,m); // self-check: stack still consistent
    ClassWriter cw=new ClassWriter(ClassWriter.COMPUTE_MAXS); cn.accept(cw);
    Files.write(Path.of(a[1]), cw.toByteArray());
    System.out.println("patched "+done+" call sites, verified");
  }
}
