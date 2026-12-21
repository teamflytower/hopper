package dev.flytower.hopper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** POST /v1/batches over HTTPS, with the server key as a Bearer token. */
public final class HttpTransport implements Transport {
    private final HttpClient client;
    private final URI uri;
    private final String key;
    private final String userAgent;
    private final Duration timeout;

    public HttpTransport(String endpoint, String key, String userAgent, Duration timeout) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.uri = URI.create(endpoint.replaceAll("/+$", "") + "/v1/batches");
        this.key = key;
        this.userAgent = userAgent;
        this.timeout = timeout;
    }

    @Override
    public Reply send(byte[] gzippedBatch) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Content-Encoding", "gzip")
                .header("User-Agent", userAgent)
                .POST(HttpRequest.BodyPublishers.ofByteArray(gzippedBatch))
                .build();
        try {
            HttpResponse<String> response =
                    client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return Reply.read(response.statusCode(), response.body());
        } catch (IOException e) {
            return new Reply.Lost(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Reply.Lost("interrupted");
        }
    }
}
