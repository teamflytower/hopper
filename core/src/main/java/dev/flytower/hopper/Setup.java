package dev.flytower.hopper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Swaps a code from the website for this server's key (format/SETUP.md) and saves the key in
 * hopper.properties, so nobody has to open the file or ever sees the key. Call it only for someone
 * who runs the server: the key decides where its stats go.
 */
public final class Setup {
    /** What to tell whoever typed the code. */
    public sealed interface Answer {
        /**
         * Send with these settings from now on. {@code server} is its name on Stats, or null.
         * {@code saved} is false when the file couldn't be written, so a restart would lose the key.
         */
        record Connected(Settings settings, String server, boolean saved) implements Answer {
            /** Leaves the key out, so it can't reach a log by accident. */
            @Override
            public String toString() {
                return "Connected[server=" + server + ", saved=" + saved + "]";
            }
        }

        /** It didn't work, and why. */
        record Refused(String message) implements Answer {}
    }

    static final Answer.Refused STILL_ASKING = new Answer.Refused("Still working on the last one. Give it a moment.");
    static final Answer.Refused BAD_CODE = new Answer.Refused("That code is wrong, already used or out of date. Get a"
            + " new one from your server's page at stats.flytower.dev/manage");
    static final Answer.Refused TOO_MANY = new Answer.Refused("Your server has as many keys as it can. Revoke one on"
            + " its page at stats.flytower.dev/manage, then type this again.");
    static final Answer.Refused SLOW_DOWN = new Answer.Refused("Too many tries. Wait a minute, then try again.");
    static final Answer.Refused FAILED =
            new Answer.Refused("That didn't work, and nothing has changed. Please try again in a minute.");
    /** Stats may have made a key that never got here. */
    static final Answer.Refused UNSURE = new Answer.Refused("We didn't hear back from Stats, so nothing has changed"
            + " here. Try again, and if the code no longer works, get a new one.");
    static final Answer.Refused BAD_FILE =
            new Answer.Refused("Hopper couldn't read its hopper.properties file. The server log says why.");

    /** Stats takes no longer code than this, and a real one is eight characters and a hyphen. */
    private static final int MAX_CODE = 32;
    /** One at a time for the whole server, whoever asks. */
    private static final String ASKER = "setup";

    private static final Pattern KEY = Pattern.compile("fsk_[A-Za-z0-9_]+");

    private final Path file;
    private final String userAgent;
    private final Duration timeout;
    private final Log log;
    private PlayerCalls calls;
    private String endpoint;

    /** @param file hopper.properties */
    public Setup(Path file, String userAgent, Duration timeout, Log log) {
        this.file = file;
        this.userAgent = userAgent;
        this.timeout = timeout;
        this.log = log;
    }

    /**
     * {@code /stats setup <code>}. Always completes with an answer, never with an exception. The key
     * is saved before it completes, so it isn't lost if the server stops meanwhile.
     */
    public synchronized CompletableFuture<Answer> use(String code) {
        String typed = code.strip();
        if (typed.isEmpty() || typed.length() > MAX_CODE) return CompletableFuture.completedFuture(BAD_CODE);
        // Read afresh, in case the address was changed since the server started.
        String to;
        try {
            to = Settings.load(file).endpoint();
            if (calls == null || !to.equals(endpoint)) {
                calls = new PlayerCalls(to, null, userAgent, timeout);
                endpoint = to;
            }
            JsonObject body = new JsonObject();
            body.addProperty("code", typed);
            return calls.call(ASKER, "POST", "/v1/setup", body.toString(), result -> read(result, to))
                    .orElseGet(() -> CompletableFuture.completedFuture(STILL_ASKING));
        } catch (IOException | IllegalArgumentException e) {
            log.error("Hopper couldn't use " + file, e);
            return CompletableFuture.completedFuture(BAD_FILE);
        }
    }

    private Answer read(PlayerCalls.Result result, String to) {
        if (result.status() == 201) {
            try {
                JsonObject o = JsonParser.parseString(result.body()).getAsJsonObject();
                String key = o.get("key").getAsString();
                String server = ShownText.clean(o.get("server").getAsString());
                if (KEY.matcher(key).matches()) {
                    return new Answer.Connected(new Settings(key, to), server, save(key));
                }
            } catch (RuntimeException e) {
                // Not what Stats sends: a proxy's page, or a wrong address.
            }
        }
        if (Reply.read(result.status(), result.body()) instanceof Reply.Problem problem) {
            switch (problem.type()) {
                case "bad-code":
                    return BAD_CODE;
                case "too-many-keys":
                    return TOO_MANY;
                case "slow-down":
                    return SLOW_DOWN;
                default:
            }
        }
        log.warn("Hopper couldn't get its server key from Flytower Stats: " + result.why());
        return result.status() >= 400 ? FAILED : UNSURE;
    }

    private boolean save(String key) {
        try {
            Settings.saveKey(file, key);
            return true;
        } catch (IOException e) {
            log.error("Hopper couldn't save its server key in " + file, e);
            return false;
        }
    }
}
