package org.kiwiproject.consul;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.google.common.net.HostAndPort;
import okhttp3.ConnectionPool;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.newsclub.net.unix.AFUNIXServerSocket;
import org.newsclub.net.unix.AFUNIXSocketAddress;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@DisabledOnOs(OS.WINDOWS)
class UnixDomainSocketConnectionPoolTest {

    private List<Closeable> closeables;
    private List<Path> paths;
    private ExecutorService executor;
    private Path socketDir;
    private Path socketA;
    private Path socketB;

    @BeforeEach
    void setUp() throws IOException {
        // Thread-safe: the accept loops add connections from background threads
        closeables = new CopyOnWriteArrayList<>();
        paths = new ArrayList<>();
        executor = Executors.newCachedThreadPool();

        // Unix domain socket paths have a short length limit, so keep this one short
        socketDir = Files.createTempDirectory(Path.of("/tmp"), "uds");
        socketA = startFakeAgent("a");
        socketB = startFakeAgent("b");
    }

    @AfterEach
    void tearDown() throws IOException {
        IOUtils.closeQuietly(closeables.toArray(Closeable[]::new));
        executor.shutdownNow();
        for (var path : paths) {
            Files.deleteIfExists(path);
        }
        Files.deleteIfExists(socketDir);
    }

    @Test
    void shouldNotReuseConnectionToAnotherSocket_WhenClientsShareConnectionPool() {
        var pool = new ConnectionPool();
        var clientA = Consul.builder().withUnixDomainSocket(socketA).withConnectionPool(pool).build();
        var clientB = Consul.builder().withUnixDomainSocket(socketB).withConnectionPool(pool).build();

        assertAll(
                () -> assertThat(clientA.statusClient().getLeader()).isEqualTo("a"),
                () -> assertThat(clientB.statusClient().getLeader()).isEqualTo("b"));
    }

    @Test
    void shouldNotReuseConnectionToAnotherSocket_WhenBuilderIsReused() {
        var builder = Consul.builder();
        var clientA = builder.withUnixDomainSocket(socketA).build();
        var clientB = builder.withUnixDomainSocket(socketB).build();

        assertAll(
                () -> assertThat(clientA.statusClient().getLeader()).isEqualTo("a"),
                () -> assertThat(clientB.statusClient().getLeader()).isEqualTo("b"));
    }

    @Test
    void shouldReuseConnection_WhenClientsUseSameSocket() {
        var pool = new ConnectionPool();
        var first = Consul.builder().withUnixDomainSocket(socketA).withConnectionPool(pool).build();
        var second = Consul.builder().withUnixDomainSocket(socketA).withConnectionPool(pool).build();

        assertAll(
                () -> assertThat(first.statusClient().getLeader()).isEqualTo("a"),
                () -> assertThat(second.statusClient().getLeader()).isEqualTo("a"),
                () -> assertThat(pool.connectionCount()).isOne());
    }

    @Test
    void shouldNotReuseSocketConnection_ForTcpClientWithSameUrl() throws IOException {
        var hostAndPort = startFakeTcpAgent("tcp");
        var pool = new ConnectionPool();
        var socketClient = buildSocketClient(hostAndPort, pool);
        var tcpClient = buildTcpClient(hostAndPort, pool);

        assertAll(
                () -> assertThat(socketClient.statusClient().getLeader()).isEqualTo("a"),
                () -> assertThat(tcpClient.statusClient().getLeader()).isEqualTo("tcp"));
    }

    @Test
    void shouldNotReuseTcpConnection_ForSocketClientWithSameUrl() throws IOException {
        var hostAndPort = startFakeTcpAgent("tcp");
        var pool = new ConnectionPool();
        var tcpClient = buildTcpClient(hostAndPort, pool);
        var socketClient = buildSocketClient(hostAndPort, pool);

        assertAll(
                () -> assertThat(tcpClient.statusClient().getLeader()).isEqualTo("tcp"),
                () -> assertThat(socketClient.statusClient().getLeader()).isEqualTo("a"));
    }

    private Consul buildSocketClient(HostAndPort hostAndPort, ConnectionPool pool) {
        return Consul.builder()
                .withHostAndPort(hostAndPort)
                .withUnixDomainSocket(socketA)
                .withConnectionPool(pool)
                .build();
    }

    private static Consul buildTcpClient(HostAndPort hostAndPort, ConnectionPool pool) {
        // Socket clients never use a proxy, and connections are only shared when proxy settings match
        return Consul.builder()
                .withHostAndPort(hostAndPort)
                .withProxy(Proxy.NO_PROXY)
                .withConnectionPool(pool)
                .build();
    }

    /**
     * Starts a server that keeps connections open and answers every request with its own name.
     */
    private Path startFakeAgent(String name) throws IOException {
        var path = socketDir.resolve(name);
        ServerSocket server = AFUNIXServerSocket.bindOn(AFUNIXSocketAddress.of(path));
        paths.add(path);
        serve(server, name);
        return path;
    }

    private HostAndPort startFakeTcpAgent(String name) throws IOException {
        var server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        serve(server, name);
        return HostAndPort.fromParts(server.getInetAddress().getHostAddress(), server.getLocalPort());
    }

    private void serve(ServerSocket server, String name) {
        closeables.add(server);
        executor.submit(() -> {
            while (!server.isClosed()) {
                var socket = server.accept();
                closeables.add(socket);
                executor.submit(() -> {
                    respondToRequests(socket, name);
                    return null;
                });
            }
            return null;
        });
    }

    private static void respondToRequests(Socket socket, String name) throws IOException {
        var body = "\"" + name + "\"";
        var response = """
                HTTP/1.1 200 OK\r
                Content-Type: application/json\r
                Content-Length: %d\r
                \r
                %s""".formatted(body.length(), body);

        try (socket;
             var reader = new BufferedReader(
                     new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // A blank line ends the headers of a GET request
                if (line.isEmpty()) {
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
                }
            }
        }
    }
}
