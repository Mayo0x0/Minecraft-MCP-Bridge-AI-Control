import java.lang.reflect.*; import java.nio.file.*; import java.util.*;
// Prints every Minecraft/Mojang member reference (from a refs list) that does not resolve in the given classpath.
public class Chk {
  static String d(Class<?> c){ if(c.isPrimitive()){ return switch(c.getName()){case "int"->"I";case "long"->"J";case "boolean"->"Z";case "float"->"F";case "double"->"D";case "void"->"V";case "byte"->"B";case "char"->"C";default->"S";};} return c.isArray()? c.getName().replace('.','/') : "L"+c.getName().replace('.','/')+";"; }
  static String md(Class<?>[] p, Class<?> r){ StringBuilder b=new StringBuilder("("); for(Class<?> x:p) b.append(d(x)); return b.append(")").append(d(r)).toString(); }
  static boolean has(Class<?> c, String kind, String name, String desc){
    Deque<Class<?>> q=new ArrayDeque<>(); q.add(c); Set<Class<?>> seen=new HashSet<>();
    while(!q.isEmpty()){ Class<?> k=q.poll(); if(k==null||!seen.add(k)) continue;
      if(kind.equals("Field")){ for(Field f:k.getDeclaredFields()) if(f.getName().equals(name)&&d(f.getType()).equals(desc)) return true; }
      else if(name.equals("<init>")){ for(Constructor<?> m:k.getDeclaredConstructors()) if(md(m.getParameterTypes(),void.class).equals(desc)) return true; return false; }
      else for(Method m:k.getDeclaredMethods()) if(m.getName().equals(name)&&md(m.getParameterTypes(),m.getReturnType()).equals(desc)) return true;
      if(k.getSuperclass()!=null) q.add(k.getSuperclass()); q.addAll(Arrays.asList(k.getInterfaces())); }
    return false; }
  public static void main(String[] a) throws Exception {
    for(String l: Files.readAllLines(Path.of(a[0]))){ String[] p=l.split(" ",2); String kind=p[0]; String r=p[1];
      if(!r.startsWith("net/minecraft")&&!r.startsWith("com/mojang")) continue;
      int dot=r.lastIndexOf('.', r.indexOf(':')); String owner=r.substring(0,dot).replace('/','.'); String nm=r.substring(dot+1,r.indexOf(':')); String desc=r.substring(r.indexOf(':')+1);
      try{ Class<?> c=Class.forName(owner,false,Chk.class.getClassLoader()); if(!has(c,kind,nm,desc)) System.out.println("MISSING "+l); }
      catch(Throwable t){ System.out.println("ERR "+l+" -> "+t); } }
    System.out.println("done"); } }

