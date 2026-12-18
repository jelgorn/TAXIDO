package eu.taxido.backend;

import java.security.Permission;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/** Java 21 test JVMs may reach their loopback fixtures and local Testcontainers ports. */
@SuppressWarnings("removal")
public final class LoopbackTestNetwork extends SecurityManager implements LauncherSessionListener {
    @Override public void launcherSessionOpened(LauncherSession session) {
        install();
    }

    static void install() {
        if (!(System.getSecurityManager() instanceof LoopbackTestNetwork)) {
            System.setSecurityManager(new LoopbackTestNetwork());
        }
    }

    @Override public void checkPermission(Permission permission) { }
    @Override public void checkPermission(Permission permission, Object context) { }

    @Override public void checkConnect(String host, int port) {
        if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host)
                && !"::1".equals(host) && !"0:0:0:0:0:0:0:1".equals(host)) {
            throw new SecurityException("Test network is restricted to loopback.");
        }
    }

    @Override public void checkConnect(String host, int port, Object context) {
        checkConnect(host,port);
    }
}
