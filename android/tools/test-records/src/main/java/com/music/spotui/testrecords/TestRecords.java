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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.instrument.ClassFileTransformer;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

/**
 * Records for each test class which methods of the project ran while it did, and which files of the project
 * it looked at. The build compares them with the present ones and leaves out a test class for which nothing
 * has changed since it passed.
 *
 * <p>Several test classes share a process, so some things happen only for the first one that needs them: the
 * static initialisation of a class, a {@code lazy} value, or the first use of a helper by a class that keeps
 * its result. What ran for those is kept with the class or the value, and counts for every later test class
 * that uses it.
 *
 * <p>If a class cannot be instrumented, nothing is recorded for the whole process, and its tests run again.
 *
 * <p>The argument of the agent names three paths, separated by {@code |}: a file with a line for each class and
 * each method ({@code class#method(types)}) of the project, a hash and the name; the folder of the records; and
 * the folder of the project's files.
 */
public final class TestRecords implements BiConsumer<String, Object>, Instrumentation.Usage {
    private final List<String> names;
    private final Map<String, Integer> ids = new HashMap<>();
    private final Path records;
    private final String root;
    private final int[] last;

    /** For each method the number of its class, for each class its own. */
    private final int[] owners;

    private final Map<Integer, int[]> parents = new ConcurrentHashMap<>();
    private final Set<Integer> stateHolders = ConcurrentHashMap.newKeySet();

    /** What ran while a class was initialised, and what a class that holds state was the first to use. */
    private final Map<Integer, Used> initialisations = new ConcurrentHashMap<>();
    private final Map<Integer, Used> firstUses = new ConcurrentHashMap<>();
    private final Map<Object, Used> values = Collections.synchronizedMap(new WeakHashMap<>());

    /** The files that were looked at, with the time of {@link Marks#now}, and those the tests wrote. */
    private final Map<String, Integer> files = new ConcurrentHashMap<>();
    private final Set<String> written = ConcurrentHashMap.newKeySet();

    private final ThreadLocal<ArrayDeque<Begun>> begun = ThreadLocal.withInitial(ArrayDeque::new);
    private final ThreadLocal<Boolean> busy = ThreadLocal.withInitial(() -> false);
    private final java.lang.reflect.Field now;

    private Object runner;
    private int runnerStart;
    private volatile boolean broken;

    private record Begun(Object what, int since) {}

    private static final class Used {
        final BitSet classes = new BitSet();
        final Set<String> files = new HashSet<>();
        int marked;
    }

    public static void premain(String arguments, java.lang.instrument.Instrumentation jvm) throws Exception {
        new TestRecords(arguments.split("\\|"), jvm);
    }

    private TestRecords(String[] paths, java.lang.instrument.Instrumentation jvm) throws Exception {
        names = Files.readAllLines(Path.of(paths[0])).stream().map(line -> line.substring(line.indexOf('\t') + 1)).toList();
        for (int id = 0; id < names.size(); id++) ids.put(names.get(id), id);
        records = Files.createDirectories(Path.of(paths[1]));
        root = clean(paths[2]) + "/";
        last = new int[names.size()];
        owners = new int[names.size()];
        for (int id = 0; id < owners.length; id++) {
            int end = names.get(id).indexOf('#');
            owners[id] = end < 0 ? id : ids.get(names.get(id).substring(0, end));
        }

        Class<?> marks = defineMarks(jvm);
        marks.getField("last").set(null, last);
        now = marks.getField("now");
        marks.getField("events").set(null, this);

        jvm.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain, byte[] bytes) {
                return name == null ? null : change(name, bytes);
            }
        }, true);
        jvm.retransformClasses(Class.class, File.class, FileInputStream.class, FileOutputStream.class, RandomAccessFile.class,
                FileSystems.getDefault().provider().getClass());
    }

    /** Puts {@link Marks} into the package {@code java.lang}, where every class loader finds the same one. */
    private static Class<?> defineMarks(java.lang.instrument.Instrumentation jvm) throws Exception {
        byte[] bytes;
        try (InputStream input = TestRecords.class.getResourceAsStream("Marks.class")) {
            bytes = input.readAllBytes();
        }
        ClassWriter writer = new ClassWriter(0);
        String own = Marks.class.getName().replace('.', '/');
        new ClassReader(bytes).accept(new ClassRemapper(writer, new SimpleRemapper(own, Instrumentation.MARKS)), 0);
        jvm.redefineModule(Object.class.getModule(), Set.of(), Map.of(),
                Map.of("java.lang", Set.of(TestRecords.class.getModule())), Set.of(), Map.of());
        return MethodHandles.privateLookupIn(Object.class, MethodHandles.lookup()).defineClass(writer.toByteArray());
    }

    private byte[] change(String name, byte[] bytes) {
        try {
            Integer id = ids.get(name);
            if (id != null) return Instrumentation.project(bytes, id, ids, this);
            return switch (name) {
                case "java/lang/Class" -> Instrumentation.starts(bytes, "name", (method, type) ->
                        method.equals("forName") && type.startsWith("(Ljava/lang/String;") ? 0 : -1);
                case "java/io/File" -> Instrumentation.starts(bytes, "file", (method, type) -> switch (method) {
                    case "exists", "isFile", "isDirectory", "length", "list", "listFiles", "normalizedList" -> 0;
                    default -> -1;
                });
                case "java/io/FileInputStream" -> Instrumentation.starts(bytes, "file", (method, type) ->
                        method.equals("<init>") && type.equals("(Ljava/io/File;)V") ? 1 : -1);
                case "java/io/FileOutputStream" -> Instrumentation.starts(bytes, "write", (method, type) ->
                        method.equals("<init>") && type.equals("(Ljava/io/File;Z)V") ? 1 : -1);
                case "java/io/RandomAccessFile" -> Instrumentation.starts(bytes, "file", (method, type) ->
                        method.equals("<init>") && type.startsWith("(Ljava/io/File;") ? 1 : -1);
                case "sun/nio/fs/WindowsFileSystemProvider", "sun/nio/fs/UnixFileSystemProvider",
                        "sun/nio/fs/LinuxFileSystemProvider", "sun/nio/fs/MacOSXFileSystemProvider" ->
                        Instrumentation.starts(bytes, "file", (method, type) -> switch (method) {
                            case "newByteChannel", "newFileChannel", "newDirectoryStream", "checkAccess", "readAttributes" ->
                                    type.startsWith("(Ljava/nio/file/Path;") ? 1 : -1;
                            default -> -1;
                        });
                case "kotlin/SynchronizedLazyImpl", "kotlin/SafePublicationLazyImpl", "kotlin/UnsafeLazyImpl" ->
                        Instrumentation.around(bytes, "getValue", "value", "valued");
                case "org/junit/runners/ParentRunner" -> Instrumentation.around(bytes, "run", "test", "tested");
                default -> null;
            };
        } catch (Throwable error) {
            fail("cannot instrument " + name, error);
            return null;
        }
    }

    private void fail(String what, Throwable error) {
        broken = true;
        System.err.println("Test records: " + what + "; nothing is recorded for the tests of this process: " + error);
    }

    // ---- What the bytecode says ----------------------------------------------------------------

    @Override
    public void parents(int id, String parent, String[] interfaces) {
        int[] all = java.util.stream.Stream.concat(java.util.stream.Stream.ofNullable(parent),
                interfaces == null ? java.util.stream.Stream.empty() : java.util.Arrays.stream(interfaces))
                .filter(ids::containsKey).mapToInt(ids::get).toArray();
        if (all.length > 0) parents.put(id, all);
    }

    @Override
    public void holdsState(int id) {
        stateHolders.add(id);
    }

    // ---- What happens while the tests run ------------------------------------------------------

    @Override
    public void accept(String event, Object subject) {
        // Handling an event can itself open files or use a lazy value.
        if (busy.get()) return;
        busy.set(true);
        try {
            switch (event) {
                case "first" -> first((Integer) subject);
                case "file" -> file(path(subject));
                case "write" -> written.add(path(subject));
                case "name" -> name((String) subject);
                case "initialise" -> begin(ids.get((String) subject));
                case "initialised" -> {
                    Used used = end(ids.get((String) subject));
                    if (used != null) initialisations.merge(ids.get((String) subject), used, TestRecords::merged);
                }
                case "value" -> value(subject);
                case "valued" -> {
                    if (!values.containsKey(subject)) {
                        Used used = end(subject);
                        if (used != null) values.put(subject, used);
                    }
                }
                case "test" -> test(subject);
                case "tested" -> tested(subject);
                default -> throw new IllegalArgumentException(event);
            }
        } catch (InvalidPathException impossible) {
            // Robolectric looks for some files under a name that the system does not allow; there are none.
            return;
        } catch (Throwable error) {
            fail("cannot handle " + event, error);
        } finally {
            busy.set(false);
        }
    }

    private int time() {
        try {
            return now.getInt(null);
        } catch (IllegalAccessException error) {
            throw new IllegalStateException(error);
        }
    }

    private synchronized int nextTime() {
        try {
            int next = now.getInt(null) + 1;
            now.setInt(null, next);
            return next;
        } catch (IllegalAccessException error) {
            throw new IllegalStateException(error);
        }
    }

    private void begin(Object what) {
        begun.get().push(new Begun(what, nextTime()));
    }

    /** What was used since {@link #begin}; null when that is not known. */
    private Used end(Object what) {
        ArrayDeque<Begun> stack = begun.get();
        while (!stack.isEmpty()) {
            Begun top = stack.pop();
            if (top.what == what || top.what.equals(what)) return usedSince(top.since);
        }
        return null;
    }

    private Used usedSince(int since) {
        Used used = new Used();
        for (int id = 0; id < last.length; id++) if (last[id] >= since) used.classes.set(id);
        files.forEach((file, time) -> {
            if (time >= since) used.files.add(file);
        });
        return used;
    }

    private static Used merged(Used one, Used other) {
        Used both = new Used();
        both.classes.or(one.classes);
        both.classes.or(other.classes);
        both.files.addAll(one.files);
        both.files.addAll(other.files);
        return both;
    }

    /** A lazy value is read: what its first reading took counts for this test class as well. */
    private void value(Object value) {
        Used used = values.get(value);
        if (used == null) {
            begin(value);
            return;
        }
        int time = time();
        if (used.marked >= runnerStart && used.marked > 0) return;
        used.marked = time;
        used.classes.stream().forEach(id -> last[id] = time);
        used.files.forEach(file -> files.put(file, time));
    }

    /** A method runs for the first time in this process: the nearest class with state that called it may keep the result. */
    private void first(int id) {
        Integer holder = holder(names.get(owners[id]));
        if (holder != null) {
            Used used = firstUses.computeIfAbsent(holder, key -> new Used());
            synchronized (used) {
                used.classes.set(id);
            }
        }
    }

    private Integer holder(String except) {
        return StackWalker.getInstance().walk(frames -> frames
                .map(frame -> frame.getClassName().replace('.', '/'))
                .filter(name -> !name.equals(except))
                .map(ids::get)
                .filter(id -> id != null && stateHolders.contains(id))
                .findFirst().orElse(null));
    }

    private void name(String name) {
        Integer id = name == null ? null : ids.get(name.replace('.', '/'));
        if (id != null) last[id] = time();
    }

    private void file(String path) {
        // The classes of the tests themselves are read from files as well, and compared in their own way.
        if (!path.startsWith(root) || path.endsWith(".class") || path.endsWith(".jar") || written.contains(path)) return;
        files.put(path, time());
        Integer holder = holder("");
        if (holder == null) return;
        Used used = firstUses.computeIfAbsent(holder, key -> new Used());
        synchronized (used) {
            used.files.add(path);
        }
    }

    private static String path(Object fileOrPath) {
        return clean(fileOrPath instanceof File file ? file.getPath() : String.valueOf(fileOrPath));
    }

    private static String clean(String path) {
        String full = new File(path).isAbsolute() ? path : new File(path).getAbsolutePath();
        return Path.of(full).normalize().toString().replace('\\', '/');
    }

    // ---- One test class ------------------------------------------------------------------------

    /** The runner of a test class begins. The runners inside a parameterized one belong to it. */
    private synchronized void test(Object started) {
        if (runner != null) return;
        runner = started;
        runnerStart = nextTime();
    }

    private void tested(Object ended) throws ReflectiveOperationException, IOException {
        Used used;
        synchronized (this) {
            if (ended != runner) return;
            used = complete(usedSince(runnerStart));
            runner = null;
        }
        if (broken) return;
        Object description = ended.getClass().getMethod("getDescription").invoke(ended);
        String test = (String) description.getClass().getMethod("getClassName").invoke(description);
        StringBuilder lines = new StringBuilder();
        // One line for each class, with the methods that ran.
        Map<String, TreeSet<String>> classes = new java.util.TreeMap<>();
        used.classes.stream().forEach(id -> {
            TreeSet<String> methods = classes.computeIfAbsent(names.get(owners[id]), key -> new TreeSet<>());
            if (owners[id] != id) methods.add(names.get(id).substring(names.get(owners[id]).length() + 1));
        });
        classes.forEach((name, methods) -> {
            lines.append(name);
            for (String method : methods) lines.append('\t').append(method);
            lines.append('\n');
        });
        for (String file : new TreeSet<>(used.files)) if (!written.contains(file)) lines.append(">").append(file.substring(root.length())).append('\n');
        Files.write(records.resolve(test + ".txt"), lines.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Adds what ran earlier for the classes that were used, and the classes they inherit from. */
    private Used complete(Used direct) {
        for (int id : direct.classes.stream().toArray()) direct.classes.set(owners[id]);
        Used all = merged(direct, new Used());
        direct.classes.stream().forEach(id -> {
            Used first = firstUses.get(id);
            if (first == null) return;
            synchronized (first) {
                all.classes.or(first.classes);
                all.files.addAll(first.files);
            }
        });
        ArrayDeque<Integer> open = new ArrayDeque<>();
        all.classes.stream().forEach(open::add);
        while (!open.isEmpty()) {
            int id = open.pop();
            BitSet more = new BitSet();
            Used initialisation = initialisations.get(id);
            if (initialisation != null) {
                more.or(initialisation.classes);
                all.files.addAll(initialisation.files);
            }
            more.set(owners[id]);
            for (int parent : parents.getOrDefault(id, new int[0])) more.set(parent);
            more.andNot(all.classes);
            all.classes.or(more);
            more.stream().forEach(open::add);
        }
        return all;
    }
}
