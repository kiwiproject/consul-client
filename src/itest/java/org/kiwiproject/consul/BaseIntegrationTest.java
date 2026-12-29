package org.kiwiproject.consul;

import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.kiwiproject.consul.Awaiting.awaitWithPollingMs;
import static org.kiwiproject.consul.ConsulTestcontainers.CONSUL_DOCKER_IMAGE_NAME;
import static org.kiwiproject.consul.TestUtils.randomUUIDString;

import com.google.common.net.HostAndPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.kiwiproject.consul.config.CacheConfig;
import org.kiwiproject.consul.config.ClientConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public abstract class BaseIntegrationTest {

    private static final Logger LOG = LoggerFactory.getLogger(BaseIntegrationTest.class);

    private final List<String> deregisterServices = new CopyOnWriteArrayList<>();

    protected static Consul client;

    public static final ConsulContainer consulContainer;

    // NOTE:
    // The following starts a consul container that will persist across all tests
    // that extend this base class. Presumably it was done this way so that a single
    // container is used instead of each test creating one. But this way doesn't
    // provide a way to shut the container down cleanly after all tests have run.
    // Test suites for all tests that extend this base class would be nice, except
    // there isn't a way to do before/after suite logic. See the discussion in this
    // issue for more details: https://github.com/junit-team/junit5/issues/456
    //
    // There is a comment in that issue with a possible workaround:
    // https://github.com/junit-team/junit5/issues/456#issuecomment-416945159
    //
    // JUnit 5.11.0 introduced BeforeSuite/AfterSuite, but after looking into it,
    // I think it will just add more complexity than perhaps it is worth right
    // now. I am adding this as an FYI that JUnit does support suites now, in
    // case we want to revisit in the future.

    // Consul writes (and fsyncs) a file for every service and check registration, even in dev
    // mode, so a slow disk on a CI runner can stall those requests. Keeping the data directory
    // in memory avoids that. The log level is "warn" so the log consumer only reports problems.
    static {
        consulContainer = new ConsulContainer(CONSUL_DOCKER_IMAGE_NAME)
                .withEnv("CONSUL_LOCAL_CONFIG", """
                        { "enable_script_checks": true, "log_level": "warn" }
                        """)
                .withTmpFs(Map.of("/consul/data", "rw"))
                .withLogConsumer(new Slf4jLogConsumer(LOG).withPrefix("consul"));
        consulContainer.start();
    }

    protected static HostAndPort defaultClientHostAndPort;

    @BeforeAll
    static void beforeAll() {
        defaultClientHostAndPort = HostAndPort.fromParts("localhost", consulContainer.getFirstMappedPort());
        client = Consul.builder()
                .withHostAndPort(defaultClientHostAndPort)
                .withClientConfiguration(new ClientConfig(CacheConfig.builder().withWatchDuration(Duration.ofSeconds(1)).build()))
                // Generous, so a briefly slow CI runner does not fail tests; none of them test timeouts
                .withReadTimeoutMillis(Duration.ofSeconds(10).toMillis())
                .withWriteTimeoutMillis(Duration.ofSeconds(10).toMillis())
                .build();

        waitForLeader();
    }

    // A newly started Consul server needs a moment to elect itself leader, and until
    // it does /v1/status/leader returns an empty string. Wait so tests that run first
    // against the shared container don't race with leader election. After the first
    // test class this returns on the first poll.
    private static void waitForLeader() {
        awaitWithPollingMs(50)
                .atMost(Duration.ofSeconds(15))
                .alias("Consul leader to be elected")
                .until(() -> isNotBlank(client.statusClient().getLeader()));
    }

    @AfterEach
    void afterEach() {
        try {
            deregisterServices.forEach(client.agentClient()::deregister);
        } catch (ConsulException e) {
            String message = createDeregistrationErrorMessage(e);
            LOG.warn(message, e.getMessage());
            throw new RuntimeException(message, e);
        } finally {
            deregisterServices.clear();
        }
    }

    private static String createDeregistrationErrorMessage(ConsulException e) {
        return String.format(
            """
                    Unable to deregister service. The serviceId was created using\
                     createAutoDeregisterServiceId, but maybe it should not have been.\
                     For example, using the /agent/services endpoint only returns\
                     services registered against the specific local agent with\
                     which you are communicating. Message from the ConsulException: [%s]""",
            e.getMessage());
    }

    protected String createAutoDeregisterServiceId() {
        var serviceId = randomUUIDString();
        LOG.info("Created auto-deregister serviceId {}", serviceId);
        deregisterServices.add(serviceId);

        return serviceId;
    }
}
