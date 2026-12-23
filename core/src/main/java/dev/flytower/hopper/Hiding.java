package dev.flytower.hopper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * A player hiding from this server's stats pages, or showing themselves again, from inside the
 * game (format/FORMAT.md, "Hiding a player"). Call it only when that player asked, for their own
 * UUID. Their values keep being sent either way.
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

    private final PlayerCalls calls;
    private final Log log;

    public Hiding(String endpoint, String key, String userAgent, Duration timeout, Log log) {
        this.calls = new PlayerCalls(endpoint, key, userAgent, timeout);
        this.log = log;
    }

    /** Hides or shows a player. Always completes with an answer, never with an exception. */
    public CompletableFuture<Answer> set(String uuid, boolean hidden) {
        return calls.call(uuid, hidden ? "PUT" : "DELETE", "/v1/players/" + uuid + "/hidden", null, result -> {
                    Answer answer = read(result.status(), result.body());
                    if (answer == Answer.FAILED) {
                        log.warn("Hopper couldn't " + (hidden ? "hide" : "show") + " a player on Flytower Stats: "
                                + result.why());
                    }
                    return answer;
                })
                .orElseGet(() -> CompletableFuture.completedFuture(Answer.STILL_ASKING));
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
