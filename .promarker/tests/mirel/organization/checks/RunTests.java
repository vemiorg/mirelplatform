import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

public class RunTests {
    public static void main(String[] names) {
        var request = LauncherDiscoveryRequestBuilder.request();
        for (int i = 1; i < names.length; i++)
            request.selectors(selectClass("jp.vemi.mirel.foundation.web.api.organization." + names[i]));
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request.build(), listener);
        var result = listener.getSummary();
        result.printFailuresTo(new java.io.PrintWriter(System.out, true));
        System.out.printf("JUnit %d/%d passed%n", result.getTestsSucceededCount(), result.getTestsFoundCount());
        if (result.getTestsSucceededCount() != Integer.parseInt(names[0])
                || result.getTestsFoundCount() != result.getTestsSucceededCount()
                || result.getTotalFailureCount() != 0) System.exit(1);
    }
}
