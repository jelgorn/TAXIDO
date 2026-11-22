package eu.taxido.backend;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Test-only loopback hop to the same disposable DB when Maven runs inside Docker Desktop. */
final class LoopbackTestDatabase implements AutoCloseable {
    private final ServerSocket listener;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();

    LoopbackTestDatabase(String testcontainersHost, int mappedPort) throws IOException {
        listener = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        workers.submit(() -> {
            while (!listener.isClosed()) {
                try {
                    Socket client = listener.accept();
                    sockets.add(client);
                    Socket database = new Socket(testcontainersHost, mappedPort);
                    sockets.add(database);
                    workers.submit(() -> copy(client, database));
                    workers.submit(() -> copy(database, client));
                } catch (IOException exception) { if (listener.isClosed()) return; }
            }
        });
    }
    int port() { return listener.getLocalPort(); }
    private void copy(Socket from, Socket to) {
        try { from.getInputStream().transferTo(to.getOutputStream()); }
        catch (IOException ignored) { /* Peer closed its disposable test connection. */ }
        finally { close(from); close(to); }
    }
    private void close(Socket socket) { sockets.remove(socket); try { socket.close(); } catch (IOException ignored) { } }
    @Override public void close() throws IOException {
        listener.close();
        for (Socket socket : sockets) close(socket);
        workers.shutdownNow();
    }
}
