import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import java.util.zip.*;
import org.jetbrains.kotlin.cli.common.ExitCode;
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;
import org.jetbrains.org.objectweb.asm.util.*;

/**
 * Compiles Kotlin files against the classes Gradle has built, many times in one warm JVM (tools/mutate.py).
 *
 * Argument: number of threads. Every line on standard input names a file with jobs; "fertig" is the
 * answer after all of them. A job is a block of "key TAB value" lines ended by an empty line:
 * id, out, log, args (file with compiler switches), base (folder with the module's classes, several),
 * first (class path in front, several), libs (file with the class path), friend (several), src (several,
 * each with a second value: the id of the mutant in it), after (a job before this one in the file that
 * must be done first).
 *
 * The classes of every source go to a folder of their own, out/id. One line per source on standard
 * output: job TAB id TAB ok|error TAB what changed: "body CLASS", "new CLASS", "init CLASS" (what runs only
 * once in a JVM) and what other files could
 * notice ("const NAME", "annotation", "metadata", "shape ..."), separated by commas; empty if nothing.
 */
public class Compile {
    static final Map<String, Map<String, byte[]>> BASES = new ConcurrentHashMap<>();
    static final Map<String, Path> JARS = new HashMap<>();

    public static void main(String[] a) throws Exception {
        System.setProperty("kotlin.environment.keepalive", "true");
        System.setProperty("idea.use.native.fs.for.win", "false");
        PrintStream answers = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err); // the compiler prints there, too
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        ExecutorService pool = Executors.newFixedThreadPool(Integer.parseInt(a[0]));
        for (String file; (file = in.readLine()) != null; ) {
            Map<String, CompletableFuture<Void>> done = new HashMap<>();
            for (Map<String, List<String>> j : jobs(Path.of(file))) {
                String id = j.get("id").get(0);
                CompletableFuture<Void> before = j.containsKey("after") ? done.get(j.get("after").get(0)) : CompletableFuture.completedFuture(null);
                done.put(id, before.thenRunAsync(() -> {
                    long started = System.currentTimeMillis();
                    Map<String, String> result = new LinkedHashMap<>();
                    try { result = run(j); }
                    catch (Throwable e) { for (String s : j.get("src")) result.put(s.split("\t")[1], "error\t" + e.toString().replaceAll("\\s+", " ")); }
                    result.forEach((source, text) -> answers.println(id + "\t" + source + "\t" + text));
                    System.err.println(id + " " + (System.currentTimeMillis() - started) + " ms, " + j.get("src").size() + " Dateien");
                }, pool));
            }
            CompletableFuture.allOf(done.values().toArray(new CompletableFuture[0])).join();
            answers.println("fertig");
        }
        System.exit(0);
    }

    static List<Map<String, List<String>>> jobs(Path file) throws IOException {
        List<Map<String, List<String>>> jobs = new ArrayList<>();
        Map<String, List<String>> job = new HashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isEmpty()) { jobs.add(job); job = new HashMap<>(); continue; }
            String[] kv = line.split("\t", 2);
            job.computeIfAbsent(kv[0], k -> new ArrayList<>()).add(kv[1]);
        }
        return jobs;
    }

    static Map<String, String> run(Map<String, List<String>> j) throws Exception {
        Path out = Path.of(j.get("out").get(0));
        Path all = out.resolve("alle");
        Files.createDirectories(all);
        Map<String, byte[]> base = new TreeMap<>();
        for (String b : j.get("base")) base.putAll(classes(b));
        List<String> sources = new ArrayList<>();
        Map<String, String> idOf = new TreeMap<>(); // package and file name -> id
        for (String s : j.get("src")) {
            String[] source = s.split("\t");
            sources.add(source[0]);
            idOf.put(packageOf(Path.of(source[0])) + Path.of(source[0]).getFileName(), source[1]);
        }
        // The old classes of these files must not be seen beside the new ones.
        Path rest = without(base, String.join("|", j.get("base")), idOf.keySet(), out);
        List<String> path = new ArrayList<>(j.getOrDefault("first", List.of()));
        path.add(rest.toString());
        path.addAll(Files.readAllLines(Path.of(j.get("libs").get(0))));
        List<String> friends = new ArrayList<>(j.getOrDefault("friend", List.of()));
        friends.addAll(j.getOrDefault("first", List.of()));
        friends.add(rest.toString());
        List<String> args = new ArrayList<>(Files.readAllLines(Path.of(j.get("args").get(0))));
        args.addAll(List.of("-no-stdlib", "-no-reflect", "-nowarn", "-d", all.toString(),
            "-classpath", String.join(File.pathSeparator, path), "-Xfriend-paths=" + String.join(",", friends)));
        args.addAll(sources);
        ExitCode code;
        try (PrintStream log = new PrintStream(new FileOutputStream(j.get("log").get(0)), true, StandardCharsets.UTF_8)) {
            code = new K2JVMCompiler().exec(log, args.toArray(new String[0]));
        }
        Map<String, Set<String>> seen = new TreeMap<>();
        for (String id : idOf.values()) seen.put(id, new TreeSet<>());
        Map<String, byte[]> made = code == ExitCode.OK ? read(all) : Map.of();
        for (Map.Entry<String, byte[]> c : made.entrySet()) {
            String name = c.getKey();
            String id = idOf.get(name.substring(0, name.lastIndexOf('/') + 1) + sourceFile(c.getValue()));
            // A class inlined from a library names the file of the library: it goes with its outer class.
            for (int at = name.lastIndexOf('$'); id == null && at > 0; at = name.lastIndexOf('$', at - 1)) {
                byte[] outer = made.get(name.substring(0, at) + ".class");
                if (outer != null) id = idOf.get(name.substring(0, name.lastIndexOf('/') + 1) + sourceFile(outer));
            }
            if (id == null) throw new IllegalStateException(name + " ohne Quelldatei");
            Path target = out.resolve(id).resolve(name);
            Files.createDirectories(target.getParent());
            Files.write(target, c.getValue());
            byte[] old = base.get(name);
            if (old == null) seen.get(id).add("new " + name);
            else if (!Arrays.equals(old, c.getValue())) {
                seen.get(id).add("body " + name);
                compare(shape(old), shape(c.getValue()), seen.get(id));
                if (!starts(old).equals(starts(c.getValue()))) seen.get(id).add("init " + name);
            }
        }
        Map<String, String> result = new LinkedHashMap<>();
        seen.forEach((id, notes) -> result.put(id, code == ExitCode.OK ? "ok\t" + String.join(",", notes) : "error\t" + code));
        return result;
    }

    static String packageOf(Path source) throws IOException {
        try (Stream<String> lines = Files.lines(source)) {
            return lines.filter(l -> l.startsWith("package ")).findFirst()
                .map(l -> l.substring(8).trim().replace("`", "").replace('.', '/') + "/").orElse("");
        }
    }

    static Map<String, byte[]> classes(String dir) {
        return BASES.computeIfAbsent(dir, d -> { try { return read(Path.of(d)); } catch (IOException e) { throw new UncheckedIOException(e); } });
    }

    static Map<String, byte[]> read(Path dir) throws IOException {
        Map<String, byte[]> found = new TreeMap<>();
        if (!Files.isDirectory(dir)) return found;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".class"))::iterator)
                found.put(dir.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f));
        }
        return found;
    }

    static Path without(Map<String, byte[]> base, String key, Set<String> hidden, Path near) throws IOException {
        synchronized (JARS) {
            String k = key + hidden;
            Path jar = JARS.get(k);
            if (jar != null) return jar;
            Path folder = near.resolve("basis");
            Files.createDirectories(folder);
            jar = folder.resolve("basis" + ProcessHandle.current().pid() + "-" + JARS.size() + ".jar");
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(jar)))) {
                zip.setLevel(1);
                for (Map.Entry<String, byte[]> c : base.entrySet()) {
                    String name = c.getKey();
                    if (hidden.contains(name.substring(0, name.lastIndexOf('/') + 1) + sourceFile(c.getValue()))) continue;
                    zip.putNextEntry(new ZipEntry(name));
                    zip.write(c.getValue());
                    zip.closeEntry();
                }
                // Without it the compiler does not find top-level functions of the module.
                for (String dir : key.split("\\|")) {
                    Path meta = Path.of(dir, "META-INF");
                    if (!Files.isDirectory(meta)) continue;
                    try (Stream<Path> files = Files.list(meta)) {
                        for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".kotlin_module"))::iterator) {
                            zip.putNextEntry(new ZipEntry("META-INF/" + f.getFileName()));
                            zip.write(Files.readAllBytes(f));
                            zip.closeEntry();
                        }
                    }
                }
            }
            JARS.put(k, jar);
            return jar;
        }
    }

    static String sourceFile(byte[] bytes) {
        String[] found = {""};
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public void visitSource(String source, String debug) { found[0] = String.valueOf(source); }
        }, ClassReader.SKIP_CODE);
        return found[0];
    }

    /** The code that runs once per JVM: the static initializer, and the constructor of an object. */
    static String starts(byte[] bytes) {
        ClassNode c = new ClassNode();
        new ClassReader(bytes).accept(c, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        boolean single = c.fields.stream().anyMatch(f -> (f.access & Opcodes.ACC_STATIC) != 0 && f.desc.equals("L" + c.name + ";"));
        StringWriter text = new StringWriter();
        for (MethodNode m : c.methods) if (m.name.equals("<clinit>") || single && m.name.equals("<init>")) {
            Textifier printer = new Textifier();
            m.accept(new TraceMethodVisitor(printer));
            printer.print(new PrintWriter(text, true));
        }
        return text.toString();
    }

    static void compare(Map<String, String> old, Map<String, String> now, Set<String> seen) {
        Set<String> all = new TreeSet<>(old.keySet());
        all.addAll(now.keySet());
        for (String k : all) if (!Objects.equals(old.get(k), now.get(k))) seen.add(k.startsWith("const ") || k.equals("metadata") ? k : k.startsWith("annotation") ? "annotation" : "shape " + k.replace(',', ' '));
    }

    /** What other files compile against: members that are not private, constants, annotations. */
    static Map<String, String> shape(byte[] bytes) {
        Map<String, String> s = new TreeMap<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            AnnotationVisitor collect(String where, String desc) {
                StringBuilder text = new StringBuilder();
                boolean metadata = desc.equals("Lkotlin/Metadata;");
                if (desc.contains("/SourceDebugExtension;") || desc.contains("compose/runtime/internal")) return null;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override public void visit(String n, Object v) { text.append(n).append('=').append(v instanceof int[] i ? Arrays.toString(i) : v).append(';'); }
                    @Override public void visitEnum(String n, String d, String v) { text.append(n).append('=').append(v).append(';'); }
                    @Override public AnnotationVisitor visitArray(String n) { text.append(n).append('['); return this; }
                    @Override public AnnotationVisitor visitAnnotation(String n, String d) { text.append(n).append('@').append(d); return this; }
                    @Override public void visitEnd() { s.put(metadata ? "metadata" : "annotation " + where + desc, text.toString()); }
                };
            }
            boolean local;
            // Lambdas and coroutines belong to one method; no other file knows them.
            @Override public void visitOuterClass(String owner, String name, String desc) { local = true; }
            @Override public void visitEnd() { if (local) s.clear(); }
            @Override public void visit(int v, int access, String name, String sig, String sup, String[] itf) { s.put("class", access + sig + sup + Arrays.toString(itf)); }
            @Override public AnnotationVisitor visitAnnotation(String d, boolean visible) { return collect("", d); }
            @Override public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                if ((access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC)) != 0) return null;
                s.put("field " + name, access + desc + sig);
                if (value != null) s.put("const " + name, value.toString());
                return null;
            }
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                if ((access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC)) != 0) return null;
                s.put("method " + name + desc, access + sig + Arrays.toString(ex));
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public AnnotationVisitor visitAnnotation(String d, boolean visible) { return collect(name + desc, d); }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
        return s;
    }
}
