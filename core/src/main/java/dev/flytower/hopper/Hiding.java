package dev.flytower.hopper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A player hiding from this server's stats pages, or showing themselves again, from inside the
 * game (format/FORMAT.md, "Hiding a player"). Call it only when that player asked, for their own
 * UUID. It runs on the HTTP client's threads, so neither the game nor a batch being sent holds it
 * up. Their values keep being sent either way.
 */
public final class Hiding {
    /** What to tell the player. */
    public enum Answer {
        HIDDEN(true, "You're hidden from this server's stats pages. Your stats are still kept, and /stats show"
                + " brings you back."),
        SHOWN(true, "You're back on this server's stats pages. /stats hide takes you off again."),
        HIDDEN_ON_WEBSITE(true, "You're hidden because of a choice you made on the website. You can change it at"
                + " stats.flytower.dev/link"),
        STILL_ASKING(false, "Still working on the last one. Give it a moment."),
        FAILED(false, "That didn't work, so nothing may have changed. Please try again in a minute.");

        private final boolean worked;
        private final String message;

        Answer(boolean worked, String message) {
            this.worked = worked;
            this.message = message;
        }

        public boolean worked() {
            return worked;
        }

        public String message() {
            return message;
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
    private final Log log;
    /** Players waiting for an answer, so nobody can pile up calls by repeating the command. */
    private final Set<String> asking = ConcurrentHashMap.newKeySet();

    public Hiding(String endpoint, String key, String userAgent, Duration timeout, Log log) {
        this.base = endpoint.replaceAll("/+$", "") + "/v1/players/";
        this.key = key;
        this.userAgent = userAgent;
        this.timeout = timeout;
        this.log = log;
    }

    /** Hides or shows a player. Always completes with an answer, never with an exception. */
    public CompletableFuture<Answer> set(String uuid, boolean hidden) {
        if (!asking.add(uuid)) return CompletableFuture.completedFuture(Answer.STILL_ASKING);
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + uuid + "/hidden"))
                .timeout(timeout)
                .header("Authorization", "Bearer " + key)
                .header("User-Agent", userAgent)
                .method(hidden ? "PUT" : "DELETE", HttpRequest.BodyPublishers.noBody())
                .build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .handle((response, error) -> {
                    asking.remove(uuid);
                    String why;
                    if (error != null) {
                        Throwable cause = error.getCause() != null ? error.getCause() : error;
                        why = cause.toString();
                    } else {
                        Answer answer = read(response.statusCode(), response.body());
                        if (answer != Answer.FAILED) return answer;
                        why = "HTTP " + response.statusCode();
                    }
                    log.warn("Hopper couldn't " + (hidden ? "hide" : "show") + " a player on Flytower Stats: " + why);
                    return Answer.FAILED;
                });
    }

    static Answer read(int status, String body) {
        if (status != 200) return Answer.FAILED;
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (!o.get("hidden").getAsBoolean()) return Answer.SHOWN;
            return o.get("source").getAsString().equals("website") ? Answer.HIDDEN_ON_WEBSITE : Answer.HIDDEN;
        } catch (RuntimeException e) {
            return Answer.FAILED; // Not what Stats sends: a proxy's page, or a wrong address.
        }
    }
}
