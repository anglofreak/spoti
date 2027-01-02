/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.testrecords;

import java.util.Map;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Adds the calls to {@link Marks} to the bytecode of the classes that a test uses. */
final class Instrumentation {
    static final String MARKS = "java/lang/SpotishitTestMarks";
    private static final int API = Opcodes.ASM9;

    /** The name of the build variant inside the names of Kotlin's internal functions; the build leaves it out as well. */
    private static final Pattern VARIANT = Pattern.compile("app_(?:mobile|tv)[A-Z][a-z]+");

    private Instrumentation() {}

    /** Whether {@code access} and {@code value} describe a static field that can change while the tests run. */
    private static boolean holdsState(int access, Object value) {
        return (access & Opcodes.ACC_STATIC) != 0 && value == null && (access & Opcodes.ACC_SYNTHETIC) == 0;
    }

    /**
     * Marks every method at its start, and the classes whose static fields, fields or class objects the methods
     * use. The start and the end of the static initialisation are events.
     */
    static byte[] project(byte[] bytes, int id, Map<String, Integer> ids, Usage usage) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(API, writer) {
            private String self;

            @Override
            public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
                self = name;
                usage.parents(id, parent, interfaces);
                super.visit(version, access, name, signature, parent, interfaces);
            }

            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String type, String signature, Object value) {
                if (holdsState(access, value)) usage.holdsState(id);
                return super.visitField(access, name, type, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String type, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, type, signature, exceptions);
                boolean initialises = name.equals("<clinit>");
                int method = ids.getOrDefault(self + "#" + VARIANT.matcher(name).replaceAll("app") + type, id);
                return new MethodVisitor(API, next) {
                    private void mark(int used) {
                        super.visitLdcInsn(used);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "hit", "(I)V", false);
                    }

                    private void initialisation(String event) {
                        super.visitLdcInsn(event);
                        super.visitLdcInsn(self);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "event", "(Ljava/lang/String;Ljava/lang/Object;)V", false);
                    }

                    @Override
                    public void visitCode() {
                        super.visitCode();
                        if (initialises) initialisation("initialise");
                        mark(method);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (initialises && opcode == Opcodes.RETURN) initialisation("initialised");
                        super.visitInsn(opcode);
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String fieldType) {
                        Integer used = owner.equals(self) ? null : ids.get(owner);
                        if (used != null) mark(used);
                        super.visitFieldInsn(opcode, owner, field, fieldType);
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof Type && ((Type) value).getSort() == Type.OBJECT) {
                            Integer used = ids.get(((Type) value).getInternalName());
                            if (used != null) mark(used);
                        }
                        super.visitLdcInsn(value);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    /** Reports an event at the start of some methods, with the argument in the given place as its subject. */
    static byte[] starts(byte[] bytes, String event, Methods methods) {
        return change(bytes, (name, type, access, next) -> {
            int place = methods.subject(name, type);
            return place < 0 ? next : new MethodVisitor(API, next) {
                @Override
                public void visitCode() {
                    super.visitCode();
                    report(mv, event, place);
                }
            };
        });
    }

    /** Reports the start and every normal end of a method without a static context, about its object. */
    static byte[] around(byte[] bytes, String method, String start, String end) {
        return change(bytes, (name, type, access, next) -> !name.equals(method) || (access & Opcodes.ACC_ABSTRACT) != 0 ? next : new MethodVisitor(API, next) {
            @Override
            public void visitCode() {
                super.visitCode();
                report(mv, start, 0);
            }

            @Override
            public void visitInsn(int opcode) {
                if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) report(mv, end, 0);
                super.visitInsn(opcode);
            }
        });
    }

    private static void report(MethodVisitor code, String event, int place) {
        code.visitLdcInsn(event);
        code.visitVarInsn(Opcodes.ALOAD, place);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "event", "(Ljava/lang/String;Ljava/lang/Object;)V", false);
    }

    private static byte[] change(byte[] bytes, Change change) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(API, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String type, String signature, String[] exceptions) {
                return change.visit(name, type, access, super.visitMethod(access, name, type, signature, exceptions));
            }
        }, 0);
        return writer.toByteArray();
    }

    private interface Change {
        MethodVisitor visit(String name, String type, int access, MethodVisitor next);
    }

    /** Which local variable of a method an event is about, or -1 for a method that is left as it is. */
    interface Methods {
        int subject(String name, String type);
    }

    /** Takes what the bytecode says about a class. */
    interface Usage {
        void parents(int id, String parent, String[] interfaces);

        void holdsState(int id);
    }
}
