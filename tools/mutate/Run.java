import java.io.*;
import java.lang.instrument.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

/**
 * Test JVM of tools/mutate.py; also its own Java agent, so that it can swap classes while it runs.
 *
 * Arguments: JUnit4 or Jupiter, result file, plan. The plan has one line per step, separated by tabs:
 *   gegenprobe  class                             all its tests on the unchanged classes
 *   tauschen    id  folders  tests  classes       swap in the changed classes, test, swap back
 *   kalt        id  -        tests  classes       the changed classes are on the class path already
 * folders are separated by '|', tests ("class#test", run first) by U+0001, classes by ','.
 *
 * Results, one line each: "test id green|rot|kaputt class name millis reason", and at the end of a step
 * "fertig id" or "unklar id reason" (then only a JVM of its own can tell).
 */
public class Run {
    interface Framework {
        /** Runs the tests of [cls] whose name is in [names] ([only]) or is not in it; ends early once [sink] returns true. */
        void run(String cls, Set<String> names, boolean only, Sink sink) throws Exception;
    }

    interface Sink {
        /** Returns true if no more tests are wanted. [name] is null if the class itself failed. */
        boolean test(String cls, String name, Throwable error, long millis);
    }

    record Red(String cls, String name) {}

    static Instrumentation jvm;
    /** The changed classes while a mutant is swapped in, by internal name. */
    static final Map<String, byte[]> active = new ConcurrentHashMap<>();
    /** Classes that somebody else (Robolectric) changed while loading: ours would not fit. */
    static final Set<String> altered = ConcurrentHashMap.newKeySet();
    static PrintStream out;
    static Framework framework;

    public static void premain(String args, Instrumentation instrumentation) {
        jvm = instrumentation;
        jvm.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
                if (name == null || redefined != null || !name.startsWith("com/avlreminder/")) return null;
                byte[] original = original(name);
                if (original == null || !Arrays.equals(original, bytes)) altered.add(name);
                return active.get(name);
            }
        });
    }

    public static void main(String[] a) throws Exception {
        framework = (Framework) Class.forName(a[0]).getDeclaredConstructor().newInstance();
        out = new PrintStream(new FileOutputStream(a[1]), true, StandardCharsets.UTF_8);
        for (String line : Files.readAllLines(Path.of(a[2]))) {
            String[] step = line.split("\t", -1);
            String id = step[1];
            try {
                if (step[0].equals("gegenprobe")) {
                    framework.run(id, Set.of(), false, (cls, name, error, ms) -> { report(id, cls, name, error, ms); return false; });
                    out.println("fertig\t" + id);
                    continue;
                }
                List<String> first = step[3].isEmpty() ? List.of() : List.of(step[3].split("\u0001"));
                List<String> classes = List.of(step[4].split(","));
                if (step[0].equals("kalt")) {
                    untilRed(id, first, classes);
                    out.println("fertig\t" + id);
                } else {
                    String unclear = swapped(id, step[2], first, classes);
                    out.println(unclear == null ? "fertig\t" + id : "unklar\t" + id + "\t" + unclear.replaceAll("\\s+", " "));
                }
            } catch (Throwable e) {
                e.printStackTrace();
                out.println("unklar\t" + id + "\t" + e.toString().replaceAll("\\s+", " "));
            }
        }
        out.println("ende");
        out.close();
        System.err.flush();
        // At once, without the shutdown of what the tests left running.
        Runtime.getRuntime().halt(0);
    }

    /** Null if the mutant is detected for sure: red with it, and the same test green right after without it. */
    static String swapped(String id, String folders, List<String> first, List<String> classes) throws Exception {
        Map<String, byte[]> changed = new HashMap<>();
        for (String folder : folders.split("\\|")) for (var c : read(Path.of(folder)).entrySet()) {
            byte[] original = original(c.getKey());
            if (original == null) return "neue Klasse " + c.getKey();
            if (!Arrays.equals(original, c.getValue())) changed.put(c.getKey(), c.getValue());
        }
        Red red;
        try {
            active.putAll(changed);
            redefine(changed);
            red = untilRed(id, first, classes);
        } catch (UnsupportedOperationException | LinkageError | UnmodifiableClassException e) {
            return "nicht tauschbar: " + e;
        } finally {
            active.clear();
            Map<String, byte[]> originals = new HashMap<>();
            for (String name : changed.keySet()) originals.put(name, original(name));
            try {
                redefine(originals);
            } catch (Throwable e) {
                // The mutant stays in: nothing after it counts. Python runs the rest again.
                e.printStackTrace();
                Runtime.getRuntime().halt(1);
            }
        }
        if (!Collections.disjoint(altered, changed.keySet())) return "beim Laden verändert: " + altered;
        if (red == null) return "bleibt grün";
        if (red.name == null) return "die Klasse startet nicht";
        int[] count = {0, 0};
        framework.run(red.cls, Set.of(red.name), true, (cls, name, error, ms) -> { count[error == null ? 0 : 1]++; return false; });
        return count[0] > 0 && count[1] == 0 ? null : "ohne Mutant nicht wieder grün: " + red.cls + "#" + red.name;
    }

    /** Runs the tests in [first], then the rest of [classes], up to the first red one. */
    static Red untilRed(String id, List<String> first, List<String> classes) throws Exception {
        Red[] red = {null};
        Sink sink = (cls, name, error, ms) -> {
            report(id, cls, name, error, ms);
            if (error != null && red[0] == null) red[0] = new Red(cls, name);
            return red[0] != null;
        };
        Map<String, Set<String>> names = new LinkedHashMap<>();
        for (String t : first) names.computeIfAbsent(t.substring(0, t.indexOf('#')), k -> new HashSet<>()).add(t.substring(t.indexOf('#') + 1));
        for (var e : names.entrySet()) if (red[0] == null) framework.run(e.getKey(), e.getValue(), true, sink);
        for (String cls : classes) if (red[0] == null) framework.run(cls, names.getOrDefault(cls, Set.of()), false, sink);
        return red[0];
    }

    static void redefine(Map<String, byte[]> classes) throws Exception {
        List<ClassDefinition> all = new ArrayList<>();
        for (Class<?> c : jvm.getAllLoadedClasses()) {
            byte[] bytes = classes.get(c.getName().replace('.', '/'));
            if (bytes != null) all.add(new ClassDefinition(c, bytes));
        }
        if (!all.isEmpty()) jvm.redefineClasses(all.toArray(new ClassDefinition[0]));
    }

    static byte[] original(String name) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Map<String, byte[]> read(Path folder) throws IOException {
        Map<String, byte[]> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".class"))::iterator)
                found.put(folder.relativize(f).toString().replace('\\', '/').replaceFirst("\\.class$", ""), Files.readAllBytes(f));
        }
        return found;
    }

    static synchronized void report(String id, String cls, String name, Throwable error, long millis) {
        String kind = error == null ? "gruen" : broken(error) ? "kaputt" : "rot";
        String text = error == null ? "" : error.toString().replaceAll("\\s+", " ");
        out.println(String.join("\t", "test", id, kind, cls, name == null ? "" : name, String.valueOf(millis), text.substring(0, Math.min(300, text.length()))));
        if (error != null) error.printStackTrace();
    }

    /** Classes that do not fit together: a fault of the separate compilation, never a detected mutant. */
    static boolean broken(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof IncompatibleClassChangeError || t instanceof VerifyError || t instanceof ClassFormatError || t instanceof ClassNotFoundException) return true;
            if (t instanceof NoClassDefFoundError && !String.valueOf(t.getMessage()).startsWith("Could not initialize")) return true;
        }
        return false;
    }
}
