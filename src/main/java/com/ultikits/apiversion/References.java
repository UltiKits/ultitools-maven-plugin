package com.ultikits.apiversion;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Collects what compiled classes need from other classes, with the first place that needs it. */
final class References {
    /** Code that catches one of these handles an older framework itself. */
    private static final Set<String> LINKAGE_ERRORS = new HashSet<>(Arrays.asList(
            "java/lang/LinkageError", "java/lang/IncompatibleClassChangeError", "java/lang/NoSuchMethodError",
            "java/lang/NoSuchFieldError", "java/lang/NoClassDefFoundError"));

    /** A member as seen from {@code owner}: a method or field signature, or an annotation attribute {@code name(}. */
    static final class Member {
        final String owner;
        final String signature;
        final boolean override;
        final String location;

        private Member(String owner, String signature, boolean override, String location) {
            this.owner = owner;
            this.signature = signature;
            this.override = override;
            this.location = location;
        }
    }

    /** Internal type name to the first place that uses it. */
    final Map<String, String> types = new LinkedHashMap<>();
    final Map<String, Member> members = new LinkedHashMap<>();
    /** Types that must have every method implemented, concrete classes and lambda interfaces, with their location. */
    final Map<String, String> implementers = new LinkedHashMap<>();

    private ClassNode source;
    private String method;
    private int line;

    References(Collection<ClassNode> classes) {
        for (ClassNode node : classes) {
            source = node;
            method = null;
            line = 0;
            scan(node);
        }
    }

    private void scan(ClassNode node) {
        if ((node.access & Opcodes.ACC_ABSTRACT) == 0) {
            implementers.put(node.name, location());
        }
        type(node.superName);
        node.interfaces.forEach(this::type);
        annotations(node.visibleAnnotations);
        for (FieldNode field : node.fields) {
            type(Type.getType(field.desc));
            annotations(field.visibleAnnotations);
        }
        for (MethodNode declared : node.methods) {
            method = declared.name;
            line = 0;
            scan(declared);
        }
    }

    private void scan(MethodNode declared) {
        type(Type.getMethodType(declared.desc));
        declared.exceptions.forEach(this::type);
        annotations(declared.visibleAnnotations);
        if (declared.visibleParameterAnnotations != null) {
            for (List<AnnotationNode> parameter : declared.visibleParameterAnnotations) {
                annotations(parameter);
            }
        }
        Set<AbstractInsnNode> guarded = new HashSet<>();
        for (TryCatchBlockNode block : declared.tryCatchBlocks) {
            if (LINKAGE_ERRORS.contains(block.type)) {
                for (AbstractInsnNode at = block.start; at != block.end; at = at.getNext()) {
                    guarded.add(at);
                }
            }
        }
        for (AbstractInsnNode at = declared.instructions.getFirst(); at != null; at = at.getNext()) {
            if (at instanceof LineNumberNode) {
                line = ((LineNumberNode) at).line;
            } else if (!guarded.contains(at)) {
                instruction(at);
            }
        }
        for (TryCatchBlockNode block : declared.tryCatchBlocks) {
            type(block.type);
        }
        if ((declared.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) == 0 && !declared.name.startsWith("<")) {
            member(source.name, declared.name + declared.desc, true);
        }
    }

    private void instruction(AbstractInsnNode at) {
        if (at instanceof MethodInsnNode) {
            MethodInsnNode call = (MethodInsnNode) at;
            member(call.owner, call.name + call.desc, false);
        } else if (at instanceof FieldInsnNode) {
            FieldInsnNode access = (FieldInsnNode) at;
            member(access.owner, access.name + ":" + access.desc, false);
        } else if (at instanceof TypeInsnNode) {
            type(((TypeInsnNode) at).desc);
        } else if (at instanceof MultiANewArrayInsnNode) {
            type(((MultiANewArrayInsnNode) at).desc);
        } else if (at instanceof LdcInsnNode) {
            constant(((LdcInsnNode) at).cst);
        } else if (at instanceof InvokeDynamicInsnNode) {
            InvokeDynamicInsnNode dynamic = (InvokeDynamicInsnNode) at;
            type(Type.getMethodType(dynamic.desc));
            implementers.putIfAbsent(Type.getReturnType(dynamic.desc).getInternalName(), location());
            for (Object argument : dynamic.bsmArgs) {
                constant(argument);
            }
        }
    }

    private void constant(Object value) {
        if (value instanceof Type) {
            type((Type) value);
        } else if (value instanceof Handle) {
            Handle handle = (Handle) value;
            boolean field = handle.getTag() <= Opcodes.H_PUTSTATIC;
            member(handle.getOwner(), handle.getName() + (field ? ":" : "") + handle.getDesc(), false);
        }
    }

    private void annotations(List<AnnotationNode> annotations) {
        if (annotations != null) {
            annotations.forEach(this::annotationValue);
        }
    }

    private void annotationValue(Object value) {
        if (value instanceof AnnotationNode) {
            AnnotationNode annotation = (AnnotationNode) value;
            type(Type.getType(annotation.desc));
            for (int i = 0; annotation.values != null && i < annotation.values.size(); i += 2) {
                member(Type.getType(annotation.desc).getInternalName(), annotation.values.get(i) + "(", false);
                annotationValue(annotation.values.get(i + 1));
            }
        } else if (value instanceof String[]) {
            String[] constant = (String[]) value;
            member(Type.getType(constant[0]).getInternalName(), constant[1] + ":" + constant[0], false);
        } else if (value instanceof List) {
            ((List<?>) value).forEach(this::annotationValue);
        } else {
            constant(value);
        }
    }

    private void member(String owner, String signature, boolean override) {
        if (!owner.startsWith("[")) {
            members.putIfAbsent(owner + "#" + signature + (override ? " override" : ""),
                    new Member(owner, signature, override, location()));
        }
        type(owner);
    }

    private void type(Type type) {
        if (type.getSort() == Type.METHOD) {
            type(type.getReturnType());
            for (Type argument : type.getArgumentTypes()) {
                type(argument);
            }
        } else if (type.getSort() == Type.ARRAY) {
            type(type.getElementType());
        } else if (type.getSort() == Type.OBJECT) {
            types.putIfAbsent(type.getInternalName(), location());
        }
    }

    private void type(String internalName) {
        if (internalName != null) {
            type(Type.getObjectType(internalName));
        }
    }

    private String location() {
        return source.name.replace('/', '.') + (method == null ? "" : "." + method)
                + (source.sourceFile == null ? "" : "(" + source.sourceFile + (line == 0 ? "" : ":" + line) + ")");
    }
}
