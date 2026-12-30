package org.kiwiproject.consul;

import org.jspecify.annotations.Nullable;
import org.kiwiproject.consul.config.ClientConfig;
import org.kiwiproject.consul.monitoring.ClientEventCallback;
import retrofit2.Retrofit;

abstract class BaseCacheableClient extends BaseClient {

    private final NetworkTimeoutConfig networkTimeoutConfig;

    protected BaseCacheableClient(String name, @Nullable Retrofit retrofit,
                                  ClientConfig config, ClientEventCallback eventCallback,
                                  NetworkTimeoutConfig networkTimeoutConfig) {
        super(name, retrofit, config, eventCallback);
        this.networkTimeoutConfig = networkTimeoutConfig;
    }

    public NetworkTimeoutConfig getNetworkTimeoutConfig() {
        return networkTimeoutConfig;
    }
}
