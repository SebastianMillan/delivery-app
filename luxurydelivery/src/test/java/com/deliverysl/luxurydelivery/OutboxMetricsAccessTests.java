package com.deliverysl.luxurydelivery;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("outbox-metrics")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "management.server.port=0",
        "spring.jpa.show-sql=false"
})
class OutboxMetricsAccessTests {
    @LocalServerPort
    int apiPort;

    @Value("${local.management.port}")
    int managementPort;

    @Test
    void onlyPrometheusIsAvailableOnTheManagementListener() throws Exception {
        assertThat(managementPort).isNotEqualTo(apiPort);
        try (var client = HttpClient.newHttpClient()) {
            assertThat(get(client, apiPort, "/healthz/live").statusCode()).isEqualTo(204);
            assertThat(get(client, apiPort, "/healthz/ready").statusCode()).isEqualTo(204);
            assertThat(get(client, apiPort, "/actuator/prometheus").statusCode()).isEqualTo(401);
            assertThat(get(client, managementPort, "/actuator/prometheus").statusCode()).isEqualTo(200);
            var crossOrigin = HttpRequest.newBuilder(localUri(managementPort, "/actuator/prometheus"))
                    .header("Origin", "https://external.example").GET().build();
            assertThat(client.send(crossOrigin, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            for (String path : new String[]{"/actuator", "/actuator/health", "/actuator/env", "/actuator/metrics"}) {
                assertThat(get(client, managementPort, path).statusCode()).isEqualTo(401);
            }
        }
    }

    private HttpResponse<Void> get(HttpClient client, int port, String path) throws Exception {
        var request = HttpRequest.newBuilder(localUri(port, path)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.discarding());
    }

    private URI localUri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
