import java.util.*;
import org.junit.platform.engine.*;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.*;

/** Runs the JUnit Jupiter classes of core for [Run]. A parameterized case is named "test case", and filtered by its test. */
public class Jupiter implements Run.Framework {
    @Override
    public void run(String cls, Set<String> names, boolean only, Run.Sink sink) {
        CancellationToken stop = CancellationToken.create();
        PostDiscoveryFilter filter = t -> FilterResult.includedIf(names.isEmpty() || !(t.getSource().orElse(null) instanceof MethodSource)
            || names.stream().anyMatch(n -> n.equals(t.getDisplayName()) || n.startsWith(t.getDisplayName() + " ")) == only);
        LauncherFactory.create().execute(LauncherExecutionRequestBuilder
            .request(LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClass(cls)).filters(filter).build())
            .cancellationToken(stop)
            .listeners(new TestExecutionListener() {
                final Map<String, Long> started = new HashMap<>();
                TestPlan plan;
                String name(TestIdentifier t) {
                    TestIdentifier parent = plan.getParent(t).orElseThrow();
                    return (parent.getSource().orElse(null) instanceof MethodSource ? parent.getDisplayName() + " " : "") + t.getDisplayName();
                }
                @Override public void testPlanExecutionStarted(TestPlan p) { plan = p; }
                @Override public void executionStarted(TestIdentifier t) { started.put(t.getUniqueId(), System.currentTimeMillis()); }
                @Override public void executionFinished(TestIdentifier t, TestExecutionResult r) {
                    Throwable error = r.getStatus() == TestExecutionResult.Status.FAILED ? r.getThrowable().orElseGet(() -> new AssertionError("ohne Grund")) : null;
                    if (r.getStatus() == TestExecutionResult.Status.ABORTED || (!t.isTest() && error == null)) return;
                    if (sink.test(cls, t.isTest() ? name(t) : null, error, System.currentTimeMillis() - started.get(t.getUniqueId()))) stop.cancel();
                }
            }).build());
    }
}
