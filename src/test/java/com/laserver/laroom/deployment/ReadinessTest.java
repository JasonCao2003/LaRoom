package com.laserver.laroom.deployment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReadinessTest {
    @Test
    void reportsUnavailableUntilRoomLoopStartsAndDuringShutdown() throws Exception {
        try (var probe = new Readiness(0); var client = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://127.0.0.1:" + probe.port() + "/readyz");
            var request = HttpRequest.newBuilder(uri).GET().build();
            assertEquals(503, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            probe.setReady(true);
            assertEquals(204, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            probe.setReady(false);
            assertEquals(503, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }
}
