package org.kiwiproject.consul;

import com.google.common.annotations.VisibleForTesting;
import okhttp3.OkHttpClient;
import org.jspecify.annotations.Nullable;
import org.kiwiproject.consul.config.ClientConfig;
import org.kiwiproject.consul.monitoring.ClientEventCallback;
import org.kiwiproject.consul.monitoring.ClientEventHandler;
import org.kiwiproject.consul.util.Http;
import retrofit2.Retrofit;

import java.nio.file.Path;

abstract class BaseClient {

    private final ClientConfig config;
    private final ClientEventHandler eventHandler;
    protected final Http http;

    protected BaseClient(String name, ClientConfig config, ClientEventCallback eventCallback) {
        this.config = config;
        this.eventHandler = new ClientEventHandler(name, eventCallback);
        this.http = new Http(eventHandler);
    }

    protected BaseClient(String name,
                         Retrofit retrofit,
                         ClientConfig config,
                         ClientEventCallback eventCallback) {
        this.config = config;
        this.eventHandler = new ClientEventHandler(name, eventCallback);
        this.http = new Http(eventHandler, unixSocketPathOf(retrofit));
    }

    @VisibleForTesting
    static @Nullable Path unixSocketPathOf(Retrofit retrofit) {
        if (retrofit.callFactory() instanceof OkHttpClient okHttpClient
                && okHttpClient.socketFactory() instanceof UnixDomainSocketFactory socketFactory) {
            return socketFactory.socketPath();
        }
        return null;
    }

    public ClientConfig getConfig() {
        return config;
    }

    public ClientEventHandler getEventHandler() { return eventHandler; }
}
