package dev.flytower.hopper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Calls to Stats that someone asked for with a command. They run on the HTTP client's threads, so
 * neither the game nor a batch being sent holds them up. Nothing is sent twice: the player tries
 * again if they want to.
 */
final class PlayerCalls {
    /** What came back: an HTTP answer, or why there wasn't one ({@code status} is then 0). */
    record Result(int status, String body, String lost) {
        /** For the server's log. */
        String why() {
            return lost != null ? lost : "HTTP " + status;
        }
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final String base;
    private final String key;
    private final String userAgent;
    private final Duration timeout;
    /** Players waiting for an answer, so nobody can pile up calls by repeating the command. */
    private final Set<String> asking = ConcurrentHashMap.newKeySet();

    /** @param key null for calls made before there is one */
    PlayerCalls(String endpoint, String key, String userAgent, Duration timeout) {
        this.base = endpoint.replaceAll("/+$", "");
        this.key = key;
        this.userAgent = userAgent;
        this.timeout = timeout;
    }

    /**
     * Makes one call for a player and reads the answer, or returns empty if they already have one
     * waiting. The future never fails unless {@code read} throws. {@code json} may be null.
     */
    <T> Optional<CompletableFuture<T>> call(
            String uuid, String method, String path, String json, Function<Result, T> read) {
        if (!asking.add(uuid)) return Optional.empty();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(timeout)
                .header("User-Agent", userAgent);
        if (key != null) request.header("Authorization", "Bearer " + key);
        if (json == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        }
        return Optional.of(client.sendAsync(
                        request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .handle((response, error) -> {
                    asking.remove(uuid);
                    if (error == null) return read.apply(new Result(response.statusCode(), response.body(), null));
                    Throwable cause = error.getCause() != null ? error.getCause() : error;
                    return read.apply(new Result(0, "", cause.toString()));
                }));
    }
}
