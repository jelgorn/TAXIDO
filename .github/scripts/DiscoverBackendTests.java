import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.maven.plugin.surefire.util.DirectoryScanner;
import org.apache.maven.surefire.api.testset.TestListResolver;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

// Use the pinned Surefire scanner followed by the same class selectors as its JUnit provider.
class DiscoverBackendTests {
    public static void main(String[] args) throws Exception {
        var includes = Arrays.asList(args[2].split(","));
        var excludes = Arrays.asList(args[3].split(","));
        var scanner = new DirectoryScanner(new File(args[0]), new TestListResolver(includes, excludes));
        var rows = new ArrayList<String>();
        try (var session = LauncherFactory.openSession()) {
            for (String owner : scanner.scan().getClasses()) {
                var plan = session.getLauncher().discover(
                        LauncherDiscoveryRequestBuilder.request().selectors(selectClass(owner)).build());
                for (TestIdentifier root : plan.getRoots()) {
                    if (!root.getUniqueIdObject().equals(UniqueId.forEngine("junit-jupiter"))) {
                        throw new IllegalStateException("Unsupported test engine");
                    }
                    for (TestIdentifier node : plan.getDescendants(root)) {
                        var segments = node.getUniqueIdObject().getSegments();
                        String type = segments.getLast().getType();
                        if (type.equals("class") || type.equals("nested-class")) {
                            if (!(node.getSource().orElseThrow() instanceof ClassSource)) {
                                throw new IllegalStateException("Unsupported test class");
                            }
                            continue;
                        }
                        if (!(node.getSource().orElseThrow() instanceof MethodSource method)
                                || segments.size() < 3 || !segments.get(1).getType().equals("class")
                                || !segments.get(1).getValue().equals(owner)) {
                            throw new IllegalStateException("Unsupported test descriptor");
                        }
                        var parent = plan.getParent(node).orElseThrow().getSource().orElseThrow();
                        if (!(parent instanceof ClassSource container)) {
                            throw new IllegalStateException("Unsupported test container");
                        }
                        String kind = switch (type) {
                            case "method" -> "single";
                            case "test-template", "test-factory" -> "generated";
                            default -> throw new IllegalStateException("Unsupported test descriptor type");
                        };
                        rows.add(String.join("\t", owner, container.getClassName(), method.getMethodName(), kind));
                    }
                }
            }
        }
        rows.sort(String::compareTo);
        Files.write(Path.of(args[1]), rows);
    }
}
