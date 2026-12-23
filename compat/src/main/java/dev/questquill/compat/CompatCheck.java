package dev.questquill.compat;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Compares a finished mod jar with a version of the mods it hooks into: every class, method and
 * field the jar uses must exist there, and so must every mixin target. The mod is compiled against
 * one version only, so a method the oldest accepted one lacks is not noticed by the compiler, and
 * the game crashes when it is reached.
 *
 * <p>Arguments: the mod jar, the package prefixes to compare ({@code dev/ftb/,guideme/}), then the
 * jars of the other mods. Exits with 1 and a list when something is missing.
 */
public final class CompatCheck {
    private final Map<String, ClassNode> libs = new HashMap<>();
    private final List<String> prefixes;
    private final Set<String> problems = new TreeSet<>();
    private int checked;

    private CompatCheck(List<String> prefixes) {
        this.prefixes = prefixes;
    }

    public static void main(String[] args) throws IOException {
        CompatCheck c = new CompatCheck(List.of(args[1].split(",")));
        for (int i = 2; i < args.length; i++) {
            read(Path.of(args[i]), c.libs);
        }
        Map<String, ClassNode> mod = new HashMap<>();
        read(Path.of(args[0]), mod);
        mod.values().forEach(c::check);
        String against = String.join(", ", Arrays.stream(args).skip(2).map(a -> Path.of(a).getFileName().toString()).toList());
        if (c.checked == 0) {
            c.problems.add("nothing to compare: wrong jar or prefixes?");
        }
        if (!c.problems.isEmpty()) {
            System.err.println(Path.of(args[0]).getFileName() + " does not fit " + against + ":");
            c.problems.forEach(p -> System.err.println("  " + p));
            System.exit(1);
        }
        System.out.println(c.checked + " references found in " + against);
    }

    private static void read(Path jar, Map<String, ClassNode> out) throws IOException {
        try (InputStream in = Files.newInputStream(jar)) {
            read(in, out);
        }
    }

    /** With the jars inside the jar (libraries shipped by a mod). */
    private static void read(InputStream in, Map<String, ClassNode> out) throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
            String n = e.getName();
            if (n.endsWith(".jar")) {
                read(new ByteArrayInputStream(zip.readAllBytes()), out);
            } else if (n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class")) {
                ClassNode node = new ClassNode();
                new ClassReader(zip.readAllBytes()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                out.put(node.name, node);
            }
        }
    }

    // ---- what the code uses ----

    private void check(ClassNode c) {
        type(c, c.superName);
        c.interfaces.forEach(i -> type(c, i));
        c.fields.forEach(f -> type(c, Type.getType(f.desc)));
        for (MethodNode m : c.methods) {
            type(c, Type.getMethodType(m.desc));
            for (AbstractInsnNode i : m.instructions) {
                switch (i) {
                    case MethodInsnNode x -> member(c, x.owner, x.name, x.desc);
                    case FieldInsnNode x -> member(c, x.owner, x.name, x.desc);
                    case TypeInsnNode x -> type(c, Type.getObjectType(x.desc));
                    case LdcInsnNode x when x.cst instanceof Type t -> type(c, t);
                    case InvokeDynamicInsnNode x -> {
                        for (Object arg : x.bsmArgs) {
                            if (arg instanceof Handle h) {
                                member(c, h.getOwner(), h.getName(), h.getDesc());
                            }
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        mixin(c);
    }

    private boolean ours(String owner) {
        return prefixes.stream().anyMatch(owner::startsWith);
    }

    private void type(ClassNode user, String name) {
        if (name != null) {
            type(user, Type.getObjectType(name));
        }
    }

    private void type(ClassNode user, Type t) {
        switch (t.getSort()) {
            case Type.ARRAY -> type(user, t.getElementType());
            case Type.METHOD -> {
                type(user, t.getReturnType());
                for (Type a : t.getArgumentTypes()) {
                    type(user, a);
                }
            }
            case Type.OBJECT -> {
                if (ours(t.getInternalName())) {
                    found(user, libs.containsKey(t.getInternalName()), "class " + t.getInternalName());
                }
            }
            default -> {
            }
        }
    }

    private void member(ClassNode user, String owner, String name, String desc) {
        if (ours(owner)) {
            found(user, libs.containsKey(owner), "class " + owner);
            if (libs.containsKey(owner)) {
                // a parent outside the jars (Minecraft) would hide a missing method: not accepted
                found(user, has(owner, name, desc), owner + "." + name + " " + desc);
            }
        }
    }

    private void found(ClassNode user, boolean ok, String what) {
        checked++;
        if (!ok) {
            problems.add(what + "  (used by " + user.name.substring(user.name.lastIndexOf('/') + 1) + ")");
        }
    }

    /** Declared in the class or a parent; of the classes not in the jars only Java's own are looked into. */
    private boolean has(String owner, String name, String desc) {
        ClassNode c = libs.get(owner);
        if (c == null) {
            return owner.startsWith("java/") && inJava(owner, name, desc);
        }
        if (c.methods.stream().anyMatch(m -> m.name.equals(name) && m.desc.equals(desc))
                || c.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc))) {
            return true;
        }
        return c.superName != null && has(c.superName, name, desc)
                || c.interfaces.stream().anyMatch(i -> has(i, name, desc));
    }

    private static boolean inJava(String owner, String name, String desc) {
        try {
            for (Class<?> k = Class.forName(owner.replace('/', '.')); k != null; k = k.getSuperclass()) {
                if (Arrays.stream(k.getDeclaredMethods()).anyMatch(m -> m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc))) {
                    return true;
                }
            }
        } catch (ClassNotFoundException e) {
            // not there: false
        }
        return false;
    }

    // ---- what the mixins hook ----

    private void mixin(ClassNode c) {
        AnnotationNode mixin = annotation(c.visibleAnnotations, c.invisibleAnnotations, "/Mixin;");
        if (mixin == null) {
            return;
        }
        List<String> targets = new ArrayList<>();
        list(mixin, "value").forEach(t -> targets.add(((Type) t).getInternalName()));
        list(mixin, "targets").forEach(t -> targets.add(((String) t).replace('.', '/')));
        for (String target : targets) {
            if (!ours(target)) {
                continue;
            }
            ClassNode t = libs.get(target);
            found(c, t != null, "mixin target class " + target);
            if (t == null) {
                continue;
            }
            for (MethodNode m : c.methods) {
                hooks(c, t, m);
            }
        }
    }

    private void hooks(ClassNode c, ClassNode target, MethodNode m) {
        for (List<AnnotationNode> all : Arrays.asList(m.visibleAnnotations, m.invisibleAnnotations)) {
            for (AnnotationNode a : all == null ? List.<AnnotationNode>of() : all) {
                if (a.desc.endsWith("/Accessor;")) {
                    // a getter's type, or a setter's one parameter
                    Type[] args = Type.getArgumentTypes(m.desc);
                    String type = (args.length == 0 ? Type.getReturnType(m.desc) : args[0]).getDescriptor();
                    Object field = value(a, "value");
                    found(c, target.fields.stream().anyMatch(f -> f.name.equals(field) && f.desc.equals(type)),
                            "mixin field " + target.name + "." + field + " " + type);
                } else if (a.desc.endsWith("/Invoker;")) {
                    found(c, target.methods.stream().anyMatch(x -> x.name.equals(value(a, "value")) && x.desc.equals(m.desc)),
                            "mixin method " + target.name + "." + value(a, "value") + " " + m.desc);
                } else if (value(a, "method") != null) {
                    for (Object name : list(a, "method")) {
                        List<MethodNode> into = target.methods.stream()
                                .filter(x -> ((String) name).equals(x.name) || name.equals(x.name + x.desc)).toList();
                        found(c, !into.isEmpty(), "mixin method " + target.name + "." + name);
                        for (Object at : list(a, "at")) {
                            if (value((AnnotationNode) at, "target") instanceof String call && !into.isEmpty()) {
                                found(c, into.stream().anyMatch(x -> uses(x, call)),
                                        "in " + target.name + "." + name + " the use of " + call);
                            }
                        }
                    }
                }
            }
        }
    }

    /** {@code call} as mixins write it: {@code Lowner;name(args)ret} or {@code Lowner;name:type}. */
    private static boolean uses(MethodNode m, String call) {
        for (AbstractInsnNode i : m.instructions) {
            if (i instanceof MethodInsnNode x && call.equals("L" + x.owner + ";" + x.name + x.desc)
                    || i instanceof FieldInsnNode y && call.equals("L" + y.owner + ";" + y.name + ":" + y.desc)) {
                return true;
            }
        }
        return false;
    }

    private static AnnotationNode annotation(List<AnnotationNode> a, List<AnnotationNode> b, String end) {
        for (List<AnnotationNode> all : Arrays.asList(a, b)) {
            for (AnnotationNode n : all == null ? List.<AnnotationNode>of() : all) {
                if (n.desc.endsWith(end)) {
                    return n;
                }
            }
        }
        return null;
    }

    private static Object value(AnnotationNode a, String key) {
        for (int i = 0; a.values != null && i < a.values.size(); i += 2) {
            if (a.values.get(i).equals(key)) {
                return a.values.get(i + 1);
            }
        }
        return null;
    }

    private static List<?> list(AnnotationNode a, String key) {
        Object v = value(a, key);
        return v == null ? List.of() : v instanceof List<?> l ? l : List.of(v);
    }
}
