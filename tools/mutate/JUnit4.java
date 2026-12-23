import java.util.*;
import org.junit.runner.*;
import org.junit.runner.manipulation.*;
import org.junit.runner.notification.*;

/** Runs the JUnit 4 classes of app and wear for [Run]. */
public class JUnit4 implements Run.Framework {
    @Override
    public void run(String cls, Set<String> names, boolean only, Run.Sink sink) throws Exception {
        Runner runner = Request.classWithoutSuiteMethod(Class.forName(cls, false, JUnit4.class.getClassLoader())).getRunner();
        if (!names.isEmpty()) try {
            new Filter() {
                @Override public boolean shouldRun(Description d) {
                    return d.isTest() ? names.contains(d.getMethodName()) == only : d.getChildren().stream().anyMatch(this::shouldRun);
                }
                @Override public String describe() { return names.toString(); }
            }.apply(runner);
        } catch (NoTestsRemainException e) {
            return; // renamed, or nothing left
        }
        RunNotifier notifier = new RunNotifier();
        notifier.addListener(new RunListener() {
            final Map<Description, Long> started = new HashMap<>();
            final Map<Description, Throwable> failed = new HashMap<>();
            void result(String name, Throwable error, long millis) { if (sink.test(cls, name, error, millis)) notifier.pleaseStop(); }
            @Override public void testStarted(Description d) { started.put(d, System.currentTimeMillis()); }
            @Override public void testFailure(Failure f) {
                if (started.containsKey(f.getDescription())) failed.putIfAbsent(f.getDescription(), f.getException());
                else result(null, f.getException(), 0);
            }
            @Override public void testFinished(Description d) { result(d.getMethodName(), failed.get(d), System.currentTimeMillis() - started.remove(d)); }
        });
        try {
            runner.run(notifier);
        } catch (StoppedByUserException e) {
            // as wanted
        }
    }
}
