package org.kiwiproject.consul;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import retrofit2.Retrofit;

import java.nio.file.Path;

class BaseClientTest {

    @Nested
    class UnixSocketPathOf {

        @Test
        void shouldReturnNull_WhenRetrofitIsNull() {
            assertThat(BaseClient.unixSocketPathOf(null)).isNull();
        }

        @Test
        void shouldReturnNull_WhenCallFactoryIsNotOkHttpClient() {
            var retrofit = new Retrofit.Builder()
                    .baseUrl("http://localhost:8500/v1/")
                    .callFactory(mock(Call.Factory.class))
                    .build();

            assertThat(BaseClient.unixSocketPathOf(retrofit)).isNull();
        }

        @Test
        void shouldReturnNull_WhenConnectingOverTcp() {
            var retrofit = retrofitUsing(new OkHttpClient());

            assertThat(BaseClient.unixSocketPathOf(retrofit)).isNull();
        }

        @Test
        void shouldReturnSocketPath_WhenConnectingOverUnixDomainSocket() {
            var socketPath = Path.of("/tmp/consul.sock");
            var okHttpClient = new OkHttpClient.Builder()
                    .socketFactory(new UnixDomainSocketFactory(socketPath))
                    .build();

            assertThat(BaseClient.unixSocketPathOf(retrofitUsing(okHttpClient))).isEqualTo(socketPath);
        }

        private Retrofit retrofitUsing(OkHttpClient okHttpClient) {
            return new Retrofit.Builder()
                    .baseUrl("http://localhost:8500/v1/")
                    .client(okHttpClient)
                    .build();
        }
    }
}
