package org.kiwiproject.consul;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.kiwiproject.consul.TestUtils.findFirstOpenPortFromOrThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.common.net.HostAndPort;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.junit5.StartStop;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.kiwiproject.consul.util.failover.ConsulFailoverInterceptor;
import org.kiwiproject.consul.util.failover.strategy.ConsulFailoverStrategy;
import org.newsclub.net.unix.AFUNIXServerSocket;
import org.newsclub.net.unix.AFUNIXSocketAddress;

import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

@DisplayName("Consul")
class ConsulTest {

    @Nested
    class WithMultipleHostAndPort {

        @ParameterizedTest
        @MethodSource("org.kiwiproject.consul.ConsulTest#multipleHostAndPortArguments")
        void shouldRequireAtLeastTwoHosts(Collection<HostAndPort> hosts) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withMultipleHostAndPort(hosts, 5_000));
        }

        @ParameterizedTest
        @ValueSource(longs = {-42L, -1L})
        void shouldNotAllowNegativeBlacklistTime(long blacklistTimeoutMillis) {
            var hosts = List.of(
                HostAndPort.fromString("consul1.acme.com:8500"),
                HostAndPort.fromString("consul2.acme.com:8500")
            );

            var expectedMessage = "Blacklist time must be positive (or zero)";
            assertAll(
                    () -> assertThatIllegalArgumentException()
                            .isThrownBy(() -> Consul.builder().withMultipleHostAndPort(hosts,
                                    blacklistTimeoutMillis).build())
                            .withMessage(expectedMessage),

                    () -> assertThatIllegalArgumentException()
                            .isThrownBy(() -> Consul.builder().withMultipleHostAndPort(hosts,
                                    Duration.ofMillis(blacklistTimeoutMillis)).build())
                            .withMessage(expectedMessage),

                    () -> assertThatIllegalArgumentException()
                            .isThrownBy(() -> Consul.builder().withMultipleHostAndPort(hosts,
                                    blacklistTimeoutMillis, TimeUnit.MILLISECONDS).build())
                            .withMessage(expectedMessage)
            );
        }
    }

    static Stream<Arguments> multipleHostAndPortArguments() {
        return Stream.of(
            arguments(List.<HostAndPort>of()),
            arguments(List.of(HostAndPort.fromString("consul1.acme.com:8500")))
        );
    }

    @Nested
    class WithFailoverInterceptor {

        @SuppressWarnings("removal")
        @Test
        void shouldRequireFailoverStrategy_Deprecated() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withFailoverInterceptor(null))
                    .withMessage("Must not provide a null strategy");
        }

        @Test
        void shouldRequireFailoverStrategy() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withFailoverInterceptorUsingStrategy(null))
                    .withMessage("Must not provide a null strategy");
        }
    }

    @Nested
    class WithConsulFailoverInterceptor {

        @Test
        void shouldRequireNonNullInterceptor() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withConsulFailoverInterceptor(null))
                    .withMessage("failoverInterceptor must not be null");
        }
    }

    @Nested
    class WithMultipleFailoverInterceptors {

        @Test
        void shouldDetectWhenConsulInterceptorAlreadySetBy_withMultipleHostAndPort() {
            var hosts = List.of(
                    HostAndPort.fromString("consul1.acme.com:8500"),
                    HostAndPort.fromString("consul2.acme.com:8500")
            );
            var consulBuilder = Consul.builder()
                    .withMultipleHostAndPort(hosts, Duration.ofSeconds(10))
                    .withFailoverInterceptorUsingStrategy(mock(ConsulFailoverStrategy.class));

            assertThat(consulBuilder.numTimesConsulFailoverInterceptorSet()).isEqualTo(2);
        }

        @Test
        void shouldDetectWhenConsulInterceptorAlreadySetBy_withConsulFailoverInterceptor() {
            var failoverInterceptor = new ConsulFailoverInterceptor(mock(ConsulFailoverStrategy.class));
            var consulBuilder = Consul.builder()
                    .withConsulFailoverInterceptor(failoverInterceptor)
                    .withFailoverInterceptorUsingStrategy(mock(ConsulFailoverStrategy.class));

            assertThat(consulBuilder.numTimesConsulFailoverInterceptorSet()).isEqualTo(2);
        }

        @SuppressWarnings("removal")
        @Test
        void shouldDetectWhenConsulInterceptorAlreadySetBy_withFailoverInterceptor_Deprecated() {
            var hosts = List.of(
                    HostAndPort.fromString("consul1.acme.com:8500"),
                    HostAndPort.fromString("consul2.acme.com:8500")
            );
            var consulBuilder = Consul.builder()
                    .withFailoverInterceptor(mock(ConsulFailoverStrategy.class))
                    .withMultipleHostAndPort(hosts, 7_500_000, TimeUnit.MICROSECONDS);

            assertThat(consulBuilder.numTimesConsulFailoverInterceptorSet()).isEqualTo(2);
        }

        @Test
        void shouldDetectWhenConsulInterceptorAlreadySetBy_withFailoverInterceptorUsingStrategy() {
            var hosts = List.of(
                    HostAndPort.fromString("consul1.acme.com:8500"),
                    HostAndPort.fromString("consul2.acme.com:8500")
            );
            var consulBuilder = Consul.builder()
                    .withFailoverInterceptorUsingStrategy(mock(ConsulFailoverStrategy.class))
                    .withMultipleHostAndPort(hosts, 7_500_000, TimeUnit.MICROSECONDS);

            assertThat(consulBuilder.numTimesConsulFailoverInterceptorSet()).isEqualTo(2);
        }
    }

    @Nested
    class WithMaxFailoverAttempts {

        @ParameterizedTest
        @ValueSource(ints = { -10, -5, -1, 0 })
        void shouldRequirePositiveNumbers(int maxFailoverAttempts) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withMaxFailoverAttempts(maxFailoverAttempts));
        }

        @Test
        void shouldReturnTheBuilder() {
            var builder = Consul.builder();
            assertThat(builder.withMaxFailoverAttempts(5)).isSameAs(builder);
        }
    }

    @Nested
    class AddSslSocketFactory {

        @Test
        void shouldDoNothingWhenSslContextIsNull() {
            var okHttpClientBuilder = new OkHttpClient.Builder();

            Consul.Builder.addSslSocketFactory(null, null, okHttpClientBuilder);

            assertThat(okHttpClientBuilder.getSslSocketFactoryOrNull$okhttp()).isNull();
            assertThat(okHttpClientBuilder.getX509TrustManagerOrNull$okhttp()).isNull();
        }

        @Test
        void shouldAddSocketFactoryAndDefaultTrustManager_WhenGivenSslContext() throws NoSuchAlgorithmException {
            var okHttpClientBuilder = new OkHttpClient.Builder();
            var sslContext = mock(SSLContext.class);
            var socketFactory = SSLContext.getDefault().getSocketFactory();
            when(sslContext.getSocketFactory()).thenReturn(socketFactory);

            Consul.Builder.addSslSocketFactory(sslContext, null, okHttpClientBuilder);

            assertThat(okHttpClientBuilder.getSslSocketFactoryOrNull$okhttp()).isSameAs(socketFactory);
            assertThat(okHttpClientBuilder.getX509TrustManagerOrNull$okhttp()).isNotNull();
        }

        @Test
        void shouldAddSocketFactoryAndGivenTrustManager_WhenGivenBoth() throws NoSuchAlgorithmException {
            var okHttpClientBuilder = new OkHttpClient.Builder();
            var sslContext = mock(SSLContext.class);
            var socketFactory = SSLContext.getDefault().getSocketFactory();
            when(sslContext.getSocketFactory()).thenReturn(socketFactory);

            var trustManager = new NonProductionX509TrustManager();

            Consul.Builder.addSslSocketFactory(sslContext, trustManager, okHttpClientBuilder);

            assertThat(okHttpClientBuilder.getSslSocketFactoryOrNull$okhttp()).isSameAs(socketFactory);
            assertThat(okHttpClientBuilder.getX509TrustManagerOrNull$okhttp()).isSameAs(trustManager);
        }
    }

    public static class NonProductionX509TrustManager implements X509TrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] x509Certificates, String authType) {
            // Trust all clients
        }

        @Override
        public void checkServerTrusted(X509Certificate[] x509Certificates, String authType) {
            // Trust all servers
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            // Return an empty array of certificate authorities
            return new X509Certificate[0];
        }
    }

    @Nested
    class WithTokenAuth {

        private static final String LEADER_RESPONSE_BODY = "\"127.0.0.1:8300\"";

        @StartStop
        public final MockWebServer server = new MockWebServer();

        @Test
        void shouldSendStaticTokenAsHeader() throws Exception {
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());

            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withTokenAuth("static-token")
                    .build();

            consul.statusClient().getLeader();

            var recordedRequest = server.takeRequest();
            assertThat(recordedRequest.getHeaders().get("X-Consul-Token")).isEqualTo("static-token");
        }

        @Test
        void shouldSendTokenFromProviderAsHeader() throws Exception {
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());

            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withTokenAuth(() -> "provider-token")
                    .build();

            consul.statusClient().getLeader();

            var recordedRequest = server.takeRequest();
            assertThat(recordedRequest.getHeaders().get("X-Consul-Token")).isEqualTo("provider-token");
        }

        @Test
        void shouldUseCurrentTokenOnEachRequest() {
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());

            var tokens = new String[]{"token-v1", "token-v2"};
            var callCount = new AtomicInteger();

            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withTokenAuth(() -> tokens[callCount.getAndIncrement()])
                    .build();

            consul.statusClient().getLeader();
            consul.statusClient().getLeader();

            assertAll(
                () -> assertThat(server.takeRequest().getHeaders().get("X-Consul-Token")).isEqualTo("token-v1"),
                () -> assertThat(server.takeRequest().getHeaders().get("X-Consul-Token")).isEqualTo("token-v2")
            );
        }

        @Test
        void shouldRejectNullTokenProvider() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withTokenAuth((AuthTokenProvider) null))
                    .withMessage("tokenProvider must not be null");
        }

        @Test
        void shouldThrowNullPointerException_WhenTokenProviderReturnsNull() {
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());

            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withTokenAuth(() -> null)
                    .build();

            assertThatNullPointerException()
                    .isThrownBy(() -> consul.statusClient().getLeader());
        }
    }

    @Nested
    class WithUnixDomainSocket {

        @Test
        void shouldReturnBuilder_WhenGivenPath() {
            var builder = Consul.builder();
            assertThat(builder.withUnixDomainSocket(Path.of("/tmp/consul.sock"))).isSameAs(builder);
        }

        @Test
        void shouldReturnBuilder_WhenGivenString() {
            var builder = Consul.builder();
            assertThat(builder.withUnixDomainSocket("/tmp/consul.sock")).isSameAs(builder);
        }

        @ParameterizedTest
        @ValueSource(strings = { "", "   ", "\t" })
        void shouldRejectBlankPath(String socketPath) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withUnixDomainSocket(socketPath))
                    .withMessage("socketPath must not be null or blank");
        }

        @Test
        void shouldRejectNullStringPath() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withUnixDomainSocket((String) null))
                    .withMessage("socketPath must not be null or blank");
        }

        @Test
        void shouldRejectNullPath() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> Consul.builder().withUnixDomainSocket((Path) null))
                    .withMessage("socketPath must not be null");
        }

        @Test
        void shouldThrowIllegalStateException_WhenBothUdsAndSslAreConfigured()
                throws NoSuchAlgorithmException {
            var builder = Consul.builder()
                    .withUnixDomainSocket("/tmp/consul.sock")
                    .withSslContext(SSLContext.getDefault());

            assertThatExceptionOfType(IllegalStateException.class)
                    .isThrownBy(builder::build)
                    .withMessage("Cannot use a Unix domain socket with SSL/TLS; " +
                            "configure withUnixDomainSocket or an SSL context, not both");
        }

        @Test
        void shouldBuildSuccessfully_WhenOnlyUdsIsConfigured() {
            var consul = Consul.builder()
                    .withUnixDomainSocket("/tmp/consul.sock")
                    .build();

            assertThat(consul).isNotNull();
        }
    }

    @Nested
    @DisabledOnOs(OS.WINDOWS)
    class RequestsOverUnixDomainSocket {

        private Path socketDir;
        private Path socketPath;
        private AFUNIXServerSocket serverSocket;
        private ExecutorService serverExecutor;

        @BeforeEach
        void setUp() throws IOException {
            // Unix domain socket paths have a short length limit, so keep this one short
            socketDir = Files.createTempDirectory(Path.of("/tmp"), "uds");
            socketPath = socketDir.resolve("consul.sock");
            serverSocket = AFUNIXServerSocket.bindOn(AFUNIXSocketAddress.of(socketPath));
            serverExecutor = Executors.newSingleThreadExecutor();
        }

        @AfterEach
        void tearDown() throws IOException {
            serverExecutor.shutdownNow();
            serverSocket.close();
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(socketDir);
        }

        @Test
        void shouldReportSocketPath_WhenRequestFailsWithIOException() {
            // Read the request, then close the connection without responding
            var requestHead = serverExecutor.submit(() -> handleOneRequest(""));
            var consul = Consul.builder().withUnixDomainSocket(socketPath).build();

            var agentClient = consul.agentClient();

            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(agentClient::getServices)
                    .withMessage("Consul request to [/v1/agent/services] over Unix domain socket [%s]" +
                            " failed due to IOException", socketPath);
            assertThat(requestHead).succeedsWithin(Duration.ofSeconds(5));
        }

        @Test
        void shouldReportSocketPath_WhenResponseIsNotSuccessful() {
            var response = """
                    HTTP/1.1 500 Internal Server Error\r
                    Content-Length: 4\r
                    Connection: close\r
                    \r
                    boom""";
            var requestHead = serverExecutor.submit(() -> handleOneRequest(response));
            var consul = Consul.builder().withUnixDomainSocket(socketPath).build();

            var agentClient = consul.agentClient();

            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(agentClient::getServices)
                    .withMessage("Consul request to [/v1/agent/services] over Unix domain socket [%s]" +
                            " failed with status [500]: boom", socketPath);
            assertThat(requestHead).succeedsWithin(Duration.ofSeconds(5));
        }

        @Test
        void shouldIncludeQueryString_InExceptionMessage() {
            var requestHead = serverExecutor.submit(() -> handleOneRequest(""));
            var consul = Consul.builder().withUnixDomainSocket(socketPath).build();

            var keyValueClient = consul.keyValueClient();

            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(() -> keyValueClient.getKeys("foo"))
                    .withMessageContaining("[/v1/kv/foo?keys=true] over Unix domain socket");
            assertThat(requestHead).succeedsWithin(Duration.ofSeconds(5));
        }

        @Test
        void shouldSendRequestOverSocket() {
            var response = """
                    HTTP/1.1 200 OK\r
                    Content-Type: application/json\r
                    Content-Length: 2\r
                    Connection: close\r
                    \r
                    {}""";
            var requestHead = serverExecutor.submit(() -> handleOneRequest(response));
            var consul = Consul.builder().withUnixDomainSocket(socketPath).build();

            assertThat(consul.agentClient().getServices()).isEmpty();
            assertThat(requestHead).succeedsWithin(Duration.ofSeconds(5))
                    .asString()
                    .startsWith("GET /v1/agent/services HTTP/1.1")
                    .contains("Host: localhost:8500\r\n");
        }

        private String handleOneRequest(String response) throws IOException {
            try (var socket = serverSocket.accept()) {
                var head = new StringBuilder();
                var input = socket.getInputStream();
                while (head.indexOf("\r\n\r\n") < 0) {
                    var nextByte = input.read();
                    if (nextByte < 0) {
                        break;
                    }
                    head.append((char) nextByte);
                }
                socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                return head.toString();
            }
        }
    }

    @Nested
    class AddUnixDomainSocketFactory {

        @Test
        void shouldDoNothing_WhenSocketPathIsNull() {
            var okHttpClientBuilder = new OkHttpClient.Builder();

            Consul.Builder.addUnixDomainSocketFactory(null, okHttpClientBuilder);

            var okHttpClient = okHttpClientBuilder.build();
            assertThat(okHttpClient.socketFactory()).isNotInstanceOf(UnixDomainSocketFactory.class);
            assertThat(okHttpClient.proxy()).isNull();
        }

        @Test
        void shouldSetSocketFactoryAndNoProxy_WhenPathIsProvided() {
            var okHttpClientBuilder = new OkHttpClient.Builder();
            var socketPath = Path.of("/tmp/consul.sock");

            Consul.Builder.addUnixDomainSocketFactory(socketPath, okHttpClientBuilder);

            var okHttpClient = okHttpClientBuilder.build();
            assertThat(okHttpClient.socketFactory()).isInstanceOf(UnixDomainSocketFactory.class);
            assertThat(okHttpClient.proxy()).isEqualTo(java.net.Proxy.NO_PROXY);
        }
    }

    @Nested
    class WithPing {

        private URL agentURL;

        @BeforeEach
        void setUp() throws MalformedURLException {
            // Find an open port where nothing is running
            var openPort = findFirstOpenPortFromOrThrow(1024);
            agentURL = URI.create("http://localhost:" + openPort).toURL();
        }

        @Test
        void shouldBuild_ByDefaultWithNoPing_WhenConsulNotRunning() {
            var consul = Consul.builder()
                    .withUrl(agentURL)
                    .build();

            assertThat(consul).isNotNull();
        }

        @Test
        void shouldFailToBuild_WhenPingEnabled_AndConsulNotRunning() {
            var builder = Consul.builder()
                    .withUrl(agentURL)
                    .withPing(true);

            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(builder::build)
                    .withMessage("Error connecting to Consul agent")
                    .havingCause()
                    .isExactlyInstanceOf(ConnectException.class);
        }
    }
}
