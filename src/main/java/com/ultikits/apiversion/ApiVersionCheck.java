package com.ultikits.apiversion;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Finds the framework members that compiled classes use and another framework version does not have. */
public final class ApiVersionCheck implements Closeable {
    private final Map<String, ClassNode> project = new TreeMap<>();
    private final References references;
    private final URLClassLoader libraries;
    private final ClassView compiled;
    private final Collection<String> ignored;

    /**
     * @param classes   the project's compiled classes
     * @param framework the UltiTools-API JAR the classes were compiled against
     * @param libraries the project's other dependencies
     * @param ignored   accepted members, as {@code package.Type} or {@code package.Type#member}
     */
    public ApiVersionCheck(Path classes, File framework, Collection<File> libraries, Collection<String> ignored)
            throws IOException {
        List<Path> files;
        try (Stream<Path> paths = Files.walk(classes)) {
            files = paths.filter(path -> path.toString().endsWith(".class")).collect(Collectors.toList());
        }
        for (Path file : files) {
            ClassNode node = new ClassNode();
            try (InputStream input = Files.newInputStream(file)) {
                new ClassReader(input).accept(node, ClassReader.SKIP_FRAMES);
            }
            project.put(node.name, node);
        }
        references = new References(project.values());
        URL[] urls = new URL[libraries.size()];
        int count = 0;
        for (File library : libraries) {
            urls[count++] = library.toURI().toURL();
        }
        // The parent of the system loader sees the whole JDK, but none of Maven's own classes.
        this.libraries = new URLClassLoader(urls, ClassLoader.getSystemClassLoader().getParent());
        compiled = new ClassView(project, framework, this.libraries);
        this.ignored = ignored;
    }

    public int classCount() {
        return project.size();
    }

    /** Describes each used or overridden framework member that {@code framework} lacks. */
    public List<String> missingFrom(File framework) throws IOException {
        try (ClassView older = new ClassView(project, framework, libraries)) {
            Set<String> missingTypes = new HashSet<>();
            Set<String> missing = new LinkedHashSet<>();
            for (Map.Entry<String, String> type : references.types.entrySet()) {
                String name = type.getKey();
                if (compiled.hasFrameworkType(name) && !older.hasFrameworkType(name)) {
                    missingTypes.add(name);
                    if (!isIgnored(name, null)) {
                        missing.add(display(name) + " | used by " + type.getValue());
                    }
                }
            }
            Set<String> reported = new HashSet<>();
            for (References.Member member : references.members.values()) {
                String owner = frameworkDeclaration(member);
                // A missing type is reported once, not again for each of its members.
                if (owner == null || missingTypes.contains(owner) || isIgnored(owner, member.signature)
                        || isPresent(older, member, owner) || !reported.add(owner + "#" + member.signature)) {
                    continue;
                }
                missing.add(display(owner) + "#" + describe(member.signature)
                        + (member.override ? " | overridden by " : " | used by ") + member.location);
            }
            for (Map.Entry<String, String> implementer : references.implementers.entrySet()) {
                for (String signature : older.unimplemented(implementer.getKey())) {
                    String owner = compiled.implementation(implementer.getKey(), signature);
                    if (owner != null && compiled.origin(owner) == ClassView.Origin.FRAMEWORK
                            && !missingTypes.contains(owner) && !isIgnored(owner, signature)
                            && reported.add(owner + "#" + signature)) {
                        missing.add(display(owner) + "#" + describe(signature)
                                + " | left abstract there and not implemented by " + implementer.getValue());
                    }
                }
            }
            return new ArrayList<>(missing);
        }
    }

    /** The framework class that provides the member at compile time, or {@code null} when none does. */
    private String frameworkDeclaration(References.Member member) throws IOException {
        for (Map.Entry<String, Integer> declared : compiled.declarations(member.owner, member.signature).entrySet()) {
            boolean framework = compiled.origin(declared.getKey()) == ClassView.Origin.FRAMEWORK;
            if (!member.override) {
                return framework ? declared.getKey() : null;
            }
            if (framework && (declared.getValue() & Opcodes.ACC_STATIC) == 0) {
                return declared.getKey();
            }
        }
        return null;
    }

    private static boolean isPresent(ClassView view, References.Member member, String declaring) throws IOException {
        for (String owner : view.declarations(member.owner, member.signature).keySet()) {
            if (!member.override || view.origin(owner) != ClassView.Origin.PROJECT) {
                return true;
            }
        }
        // A missing type in between hides what its supertypes have; that type is reported itself.
        return view.isIncomplete(member.owner) && !view.declarations(declaring, member.signature).isEmpty();
    }

    private boolean isIgnored(String owner, String signature) {
        String type = display(owner);
        return ignored.contains(type)
                || signature != null && ignored.contains(type + "#" + signature.split("[(:]", 2)[0]);
    }

    private static String display(String internalName) {
        return internalName.replace('/', '.');
    }

    private static String describe(String signature) {
        int field = signature.indexOf(':');
        if (field >= 0) {
            return signature.substring(0, field) + ": " + Type.getType(signature.substring(field + 1)).getClassName();
        }
        int start = signature.indexOf('(');
        String name = signature.substring(0, start);
        if (signature.endsWith("(")) {
            return name + "()";
        }
        Type type = Type.getMethodType(signature.substring(start));
        List<String> arguments = new ArrayList<>();
        for (Type argument : type.getArgumentTypes()) {
            arguments.add(argument.getClassName());
        }
        return name + "(" + String.join(", ", arguments) + "): " + type.getReturnType().getClassName();
    }

    @Override
    public void close() throws IOException {
        compiled.close();
        libraries.close();
    }
}
