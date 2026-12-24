package com.ultikits.apiversion;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

/** The project's classes as they would link against one framework JAR. */
final class ClassView implements Closeable {
    enum Origin { PROJECT, FRAMEWORK, LIBRARY }

    private final Map<String, ClassNode> project;
    private final JarFile framework;
    private final ClassLoader libraries;
    private final Map<String, ClassNode> loaded = new HashMap<>();

    ClassView(Map<String, ClassNode> project, File framework, ClassLoader libraries) throws IOException {
        this.project = project;
        this.framework = new JarFile(framework);
        this.libraries = libraries;
    }

    Origin origin(String name) {
        if (project.containsKey(name)) {
            return Origin.PROJECT;
        }
        return framework.getEntry(name + ".class") != null ? Origin.FRAMEWORK : Origin.LIBRARY;
    }

    /** Whether the framework JAR has this class and other plugins may use it. */
    boolean hasFrameworkType(String name) throws IOException {
        return origin(name) == Origin.FRAMEWORK && (find(name).access & Opcodes.ACC_PUBLIC) != 0;
    }

    /**
     * Returns the accessible declarations of a member in a class and its supertypes, nearest first,
     * as declaring class to access flags. A signature ending in {@code '('} matches any descriptor.
     */
    Map<String, Integer> declarations(String owner, String signature) throws IOException {
        Map<String, Integer> found = new LinkedHashMap<>();
        collect(owner, signature, found);
        return found;
    }

    private void collect(String name, String signature, Map<String, Integer> found) throws IOException {
        ClassNode type = name == null ? null : find(name);
        if (type == null) {
            return;
        }
        // The project may use its own private members; everything else must be visible to it.
        int visible = origin(name) == Origin.PROJECT ? -1 : Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED;
        for (MethodNode method : type.methods) {
            add(name, method.name + method.desc, method.access, visible, signature, found);
        }
        for (FieldNode field : type.fields) {
            add(name, field.name + ":" + field.desc, field.access, visible, signature, found);
        }
        // Constructors are not inherited.
        if (!signature.startsWith("<init>")) {
            collect(type.superName, signature, found);
            for (String parent : type.interfaces) {
                collect(parent, signature, found);
            }
        }
    }

    private static void add(String owner, String candidate, int access, int visible, String signature,
                            Map<String, Integer> found) {
        boolean matches = signature.endsWith("(") ? candidate.startsWith(signature) : candidate.equals(signature);
        if (matches && (visible == -1 || (access & visible) != 0)) {
            found.putIfAbsent(owner, access);
        }
    }

    private ClassNode find(String name) throws IOException {
        ClassNode own = project.get(name);
        if (own != null) {
            return own;
        }
        if (!loaded.containsKey(name)) {
            loaded.put(name, load(name + ".class"));
        }
        return loaded.get(name);
    }

    private ClassNode load(String path) throws IOException {
        ZipEntry entry = framework.getEntry(path);
        try (InputStream input = entry != null ? framework.getInputStream(entry) : libraries.getResourceAsStream(path)) {
            if (input == null) {
                return null;
            }
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    @Override
    public void close() throws IOException {
        framework.close();
    }
}
