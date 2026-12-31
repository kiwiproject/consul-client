package org.kiwiproject.consul;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.InstanceOfAssertFactories.type;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.kiwiproject.consul.TestUtils.findFirstOpenPortFromOrThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.net.HostAndPort;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.junit5.StartStop;
import okhttp3.OkHttpClient;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.kiwiproject.consul.monitoring.ClientEventCallback;
import org.kiwiproject.consul.util.bookend.ConsulBookend;
import org.kiwiproject.consul.util.bookend.ConsulBookendContext;
import org.kiwiproject.consul.util.failover.ConsulFailoverInterceptor;
import org.kiwiproject.consul.util.failover.strategy.ConsulFailoverStrategy;

import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;
import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

@DisplayName("Consul")
class ConsulTest {

    private static final String LEADER_RESPONSE_BODY = "\"127.0.0.1:8300\"";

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
    class WithHttps {

        @ParameterizedTest
        @CsvSource(textBlock = """
                http,  true,  /consul,     https, /consul
                http,  true,  /a/b/,       https, /a/b
                http,  true,  /con%20sul,  https, /con%20sul
                https, false, /consul,     http,  /consul
                """)
        void shouldKeepUrlPath_WhenChangingScheme(String originalScheme,
                                                  boolean withHttps,
                                                  String path,
                                                  String expectedScheme,
                                                  String expectedPath) {
            // Nothing listens on this port, so the exception message shows the requested URL
            var port = findFirstOpenPortFromOrThrow(1024);
            var statusClient = Consul.builder()
                    .withUrl(originalScheme + "://localhost:" + port + path)
                    .withHttps(withHttps)
                    .build()
                    .statusClient();

            var expectedUrl = expectedScheme + "://localhost:" + port + expectedPath + "/v1/status/leader";
            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(statusClient::getLeader)
                    .withMessageContaining("[" + expectedUrl + "]");
        }
    }

    @Nested
    class RequestCustomization {

        @StartStop
        public final MockWebServer server = new MockWebServer();

        @BeforeEach
        void setUp() {
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());
        }

        @Test
        void shouldSendBasicAuthHeader() throws InterruptedException {
            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withBasicAuth("alice", "s3cret")
                    .build();

            consul.statusClient().getLeader();

            var expectedCredentials = Base64.getEncoder()
                    .encodeToString("alice:s3cret".getBytes(StandardCharsets.UTF_8));
            assertThat(server.takeRequest().getHeaders().get("Authorization"))
                    .isEqualTo("Basic " + expectedCredentials);
        }

        @Test
        void shouldSendCustomHeaders() throws InterruptedException {
            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withHeaders(Map.of("X-First", "one", "X-Second", "two"))
                    .build();

            consul.statusClient().getLeader();

            var headers = server.takeRequest().getHeaders();
            assertAll(
                    () -> assertThat(headers.get("X-First")).isEqualTo("one"),
                    () -> assertThat(headers.get("X-Second")).isEqualTo("two")
            );
        }

        @Test
        void shouldInvokeConsulBookendBeforeAndAfterRequest() {
            var consulBookend = mock(ConsulBookend.class);
            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withConsulBookend(consulBookend)
                    .build();

            consul.statusClient().getLeader();

            var inOrder = inOrder(consulBookend);
            inOrder.verify(consulBookend).pre(eq("/v1/status/leader"), any(ConsulBookendContext.class));
            inOrder.verify(consulBookend).post(eq(200), any(ConsulBookendContext.class));
        }

        @Test
        void shouldInvokeClientEventCallback() {
            var callback = mock(ClientEventCallback.class);
            var consul = Consul.builder()
                    .withUrl(server.url("/").toString())
                    .withClientEventCallback(callback)
                    .build();

            consul.statusClient().getLeader();

            // The callback is invoked asynchronously
            verify(callback, timeout(1_000)).onHttpRequestSuccess(eq("status"), eq("GET"), any());
        }
    }

    @Nested
    class WithTls {

        @StartStop
        public final MockWebServer server = new MockWebServer();

        private HandshakeCertificates clientCertificates;

        @BeforeEach
        void setUp() {
            // The certificate is deliberately not issued for "localhost", so hostname verification
            // fails unless a custom HostnameVerifier accepts it
            var serverCertificate = new HeldCertificate.Builder()
                    .addSubjectAlternativeName("consul.example.com")
                    .build();
            var serverCertificates = new HandshakeCertificates.Builder()
                    .heldCertificate(serverCertificate)
                    .build();
            clientCertificates = new HandshakeCertificates.Builder()
                    .addTrustedCertificate(serverCertificate.certificate())
                    .build();

            server.useHttps(serverCertificates.sslSocketFactory());
            server.enqueue(new MockResponse.Builder().code(200).body(LEADER_RESPONSE_BODY).build());
        }

        private Consul.Builder httpsBuilder() {
            return Consul.builder()
                    .withUrl("http://localhost:" + server.getPort())
                    .withHttps(true)
                    .withSslContext(clientCertificates.sslContext());
        }

        @Test
        void shouldUseHttps_WithGivenHostnameVerifier() throws InterruptedException {
            var verifiedHosts = new ArrayList<String>();
            var consul = httpsBuilder()
                    .withHostnameVerifier((hostname, session) -> verifiedHosts.add(hostname))
                    .build();

            assertThat(consul.statusClient().getLeader()).isEqualTo("127.0.0.1:8300");

            assertThat(verifiedHosts).containsOnly("localhost");
            assertThat(server.takeRequest().getUrl().scheme()).isEqualTo("https");
        }

        @Test
        void shouldRejectHostname_WhenNoHostnameVerifierIsGiven() {
            var statusClient = httpsBuilder().build().statusClient();

            assertThatExceptionOfType(ConsulException.class)
                    .isThrownBy(statusClient::getLeader)
                    .satisfies(e -> assertThat(e).hasStackTraceContaining("Hostname localhost not verified"));
        }

        // The SSLContext performs the handshake, so the trust manager given to the builder has no
        // visible effect on a request. Check that it reaches the OkHttpClient instead.
        @Test
        void shouldConfigureGivenTrustManager() {
            var trustManager = clientCertificates.trustManager();

            var consul = httpsBuilder()
                    .withTrustManager(trustManager)
                    .build();

            assertThat(consul)
                    .extracting("okHttpClient", as(type(OkHttpClient.class)))
                    .extracting(OkHttpClient::x509TrustManager)
                    .isSameAs(trustManager);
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
