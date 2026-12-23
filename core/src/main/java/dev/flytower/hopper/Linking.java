package dev.flytower.hopper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * A player linking themselves to their Flytower account from inside the game (format/LINKING.md).
 * Call it only when that player asked, for themselves. It works both ways: {@link #newCode} gives
 * them a code to type on the website, and {@link #check} then {@link #confirm} use a code the
 * website gave them.
 *
 * <p>Whether this server may link players is for Stats to say, so nothing here decides it.
 */
public final class Linking {
    /** What to tell the player. */
    public sealed interface Answer {
        /** Type this on the website within {@code minutes}. */
        record Code(String code, long minutes) implements Answer {}

        /** Nothing has changed yet: is this really their account? {@code account} may be null. */
        record Confirm(String account) implements Answer {}

        record Linked(String account) implements Answer {}

        /** It didn't work, and why. */
        record Refused(String message) implements Answer {}
    }

    static final Answer.Refused STILL_ASKING = new Answer.Refused("Still working on the last one. Give it a moment.");
    static final Answer.Refused BAD_CODE = new Answer.Refused(
            "That code is wrong, already used or out of date. Get a new one at stats.flytower.dev/link");
    /** Only Stats before per-server links says this, so format/LINKING.md no longer lists it. */
    static final Answer.Refused UNAVAILABLE =
            new Answer.Refused("You can't link your account from this server at the moment.");
    static final Answer.Refused OFFLINE_MODE = new Answer.Refused(
            "You can't link your account from this server, because it doesn't check who players are with Mojang.");
    static final Answer.Refused TOO_MANY = new Answer.Refused("That account has as many players as it can. Unlink one"
            + " at stats.flytower.dev/link, then try again.");
    static final Answer.Refused SLOW_DOWN = new Answer.Refused("Too many tries. Wait a minute, then try again.");
    static final Answer.Refused FAILED =
            new Answer.Refused("That didn't work, and nothing has changed. Please try again in a minute.");
    /** Stats may have made the link even though its answer never came. */
    static final Answer.Refused UNSURE = new Answer.Refused(
            "We didn't hear back, so you may or may not be linked. You can check at stats.flytower.dev/link");
    static final Answer.Refused NOTHING_TO_CONFIRM =
            new Answer.Refused("There's nothing to confirm. Type /stats link and your code from the website first.");

    /** Stats takes no longer code than this, and a real one is six characters. */
    private static final int MAX_CODE = 32;
    /** As long as a code lasts. */
    private static final long CONFIRM_NANOS = Duration.ofMinutes(5).toNanos();
    private static final int MAX_ACCOUNT = 64;

    /** A code whose account the player has been shown, by {@code System.nanoTime} deadline. */
    private record Shown(String code, long until) {}

    private final PlayerCalls calls;
    private final Log log;
    private final LongSupplier nanos;
    /** By UUID. Confirming only works from here, so nobody can skip seeing whose account it is. */
    private final Map<String, Shown> shown = new ConcurrentHashMap<>();

    public Linking(String endpoint, String key, String userAgent, Duration timeout, Log log) {
        this(endpoint, key, userAgent, timeout, log, System::nanoTime);
    }

    Linking(String endpoint, String key, String userAgent, Duration timeout, Log log, LongSupplier nanos) {
        this.calls = new PlayerCalls(endpoint, key, userAgent, timeout);
        this.log = log;
        this.nanos = nanos;
    }

    /** {@code /stats link}: a code for the player to type on the website. */
    public CompletableFuture<Answer> newCode(String uuid, String name) {
        return call(uuid, "/v1/link-codes", body(uuid, name), FAILED, result -> {
            if (result.status() != 201) return null;
            JsonObject o = JsonParser.parseString(result.body()).getAsJsonObject();
            return new Answer.Code(
                    o.get("code").getAsString(), Math.max(1, o.get("expiresIn").getAsLong() / 60));
        });
    }

    /** {@code /stats link <code>}: whose account the code is for. Changes nothing. */
    public CompletableFuture<Answer> check(String uuid, String name, String code) {
        String typed = code.strip();
        if (typed.isEmpty() || typed.length() > MAX_CODE) return CompletableFuture.completedFuture(BAD_CODE);
        long now = nanos.getAsLong();
        shown.values().removeIf(s -> s.until() - now <= 0);
        JsonObject body = body(uuid, name);
        body.addProperty("code", typed);
        return call(uuid, "/v1/links", body, FAILED, result -> {
            // Whatever comes back, an earlier code is no longer the one they're looking at.
            shown.remove(uuid);
            JsonObject o = linkReply(result, "confirm");
            if (o == null) return null;
            Answer answer = new Answer.Confirm(account(o));
            shown.put(uuid, new Shown(typed, nanos.getAsLong() + CONFIRM_NANOS));
            return answer;
        });
    }

    /** {@code /stats link confirm}: links the player to the account {@link #check} last named. */
    public CompletableFuture<Answer> confirm(String uuid, String name) {
        Shown s = shown.get(uuid);
        if (s == null || s.until() - nanos.getAsLong() <= 0) {
            return CompletableFuture.completedFuture(NOTHING_TO_CONFIRM);
        }
        JsonObject body = body(uuid, name);
        body.addProperty("code", s.code());
        body.addProperty("confirm", true);
        return call(uuid, "/v1/links", body, UNSURE, result -> {
            JsonObject o = linkReply(result, "linked");
            if (o == null) return null;
            shown.remove(uuid);
            return new Answer.Linked(account(o));
        });
    }

    /**
     * Always completes with an answer, never with an exception. {@code read} returns null, or
     * throws, for anything but success; {@code lost} is what to say when Stats gave no reason.
     */
    private CompletableFuture<Answer> call(
            String uuid, String path, JsonObject body, Answer.Refused lost, Function<PlayerCalls.Result, Answer> read) {
        return calls.call(uuid, "POST", path, body.toString(), result -> {
                    Answer answer = null;
                    try {
                        answer = read.apply(result);
                    } catch (RuntimeException e) {
                        // Not what Stats sends: a proxy's page, or a wrong address.
                    }
                    if (answer == null) answer = refusal(result);
                    if (answer != null) return answer;
                    log.warn("Hopper couldn't link a player on Flytower Stats: " + result.why());
                    // A 4xx was turned down before anything changed.
                    return result.status() >= 400 && result.status() < 500 ? FAILED : lost;
                })
                .orElseGet(() -> CompletableFuture.completedFuture(STILL_ASKING));
    }

    /** The problems a player can be told about, or null for any other. */
    private static Answer refusal(PlayerCalls.Result result) {
        if (!(Reply.read(result.status(), result.body()) instanceof Reply.Problem problem)) return null;
        return switch (problem.type()) {
            case "bad-code" -> BAD_CODE;
            case "linking-unavailable" -> UNAVAILABLE;
            case "offline-mode" -> OFFLINE_MODE;
            case "too-many-players" -> TOO_MANY;
            case "slow-down" -> SLOW_DOWN;
            default -> null;
        };
    }

    private static JsonObject body(String uuid, String name) {
        JsonObject player = new JsonObject();
        player.addProperty("uuid", uuid);
        player.addProperty("name", name);
        JsonObject body = new JsonObject();
        body.add("player", player);
        return body;
    }

    private static JsonObject linkReply(PlayerCalls.Result result, String status) {
        if (result.status() != 200) return null;
        JsonObject o = JsonParser.parseString(result.body()).getAsJsonObject();
        return o.get("status").getAsString().equals(status) ? o : null;
    }

    /**
     * The account's name, fit to show in chat. Its owner chose it, so it can't bring colours, line
     * breaks or hidden characters that would make the question read as something else.
     */
    private static String account(JsonObject o) {
        JsonElement name = o.get("account");
        if (name == null || name.isJsonNull()) return null;
        String plain = name.getAsString()
                .replaceAll("§.?", "")
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "")
                .strip();
        if (plain.codePointCount(0, plain.length()) > MAX_ACCOUNT) {
            plain = plain.substring(0, plain.offsetByCodePoints(0, MAX_ACCOUNT)) + "…";
        }
        return plain.isEmpty() ? null : plain;
    }
}
