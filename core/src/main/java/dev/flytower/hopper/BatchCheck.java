package dev.flytower.hopper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks a batch against format 1: format/batch.schema.json, plus the two rules the schema can't
 * say (each player once, at most 500,000 values). Hopper checks every batch it cuts before sending
 * it, and the tests run every fixture in format/fixtures through it.
 */
public final class BatchCheck {
    public static final int MAX_PLAYERS = 1000;
    public static final int MAX_EVENTS = 10_000;
    public static final int MAX_VALUES = 500_000;
    public static final long MAX_SEQ = 9007199254740991L;
    public static final long MAX_VALUE = 2147483647L;

    private static final Pattern UUID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern COLLECTOR_NAME = Pattern.compile("^[a-z0-9-]{1,32}$");
    private static final Pattern PLAYER_NAME = Pattern.compile("^[^\\p{C}\\s]+$", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern STAT_KEY = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final Pattern OTHER_EVENT = Pattern.compile("^(?!(join|leave)$)[a-z0-9_.:-]{1,64}$");
    // The schema's own pattern: a real calendar date, UTC, with a Z.
    private static final Pattern DATE_TIME = Pattern.compile(
            "^(?:(?:\\d\\d[2468][048]|\\d\\d[13579][26]|\\d\\d0[48]|[02468][048]00|[13579][26]00)-02-29|\\d{4}-(?:(?:0[13578]|1[02])-(?:0[1-9]|[12]\\d|3[01])|(?:0[469]|11)-(?:0[1-9]|[12]\\d|30)|(?:02)-(?:0[1-9]|1\\d|2[0-8])))T(?:(?:[01]\\d|2[0-3]):[0-5]\\d:[0-5]\\d(?:\\.\\d+)?(?:Z))$");

    private final List<String> issues = new ArrayList<>();

    private BatchCheck() {}

    /** What is wrong with the batch, as {@code path: message} lines. Empty when it is valid. */
    public static List<String> issues(JsonElement batch) {
        BatchCheck check = new BatchCheck();
        check.root(batch);
        return List.copyOf(check.issues);
    }

    private void fail(String path, String message) {
        issues.add(path + ": " + message);
    }

    private void root(JsonElement el) {
        JsonObject root = object(el, "");
        if (root == null) return;

        BigDecimal format = number(root.get("format"), "format");
        if (format != null && format.compareTo(BigDecimal.ONE) != 0) fail("format", "must be 1");

        JsonObject c = object(required(root, "collector", ""), "collector");
        if (c != null) {
            string(c, "instance", "collector", UUID, 0, 0);
            integer(required(c, "seq", "collector"), "collector.seq", 1, MAX_SEQ);
            string(c, "name", "collector", COLLECTOR_NAME, 0, 0);
            string(c, "version", "collector", null, 1, 32);
            string(c, "minecraft", "collector", null, 1, 32);
            JsonElement online = required(c, "onlineMode", "collector");
            if (online != null && !(online.isJsonPrimitive() && online.getAsJsonPrimitive().isBoolean())) {
                fail("collector.onlineMode", "must be true or false");
            }
        }

        string(root, "world", "", UUID, 0, 0);
        string(root, "sentAt", "", DATE_TIME, 0, 0);

        JsonArray players = array(required(root, "players", ""), "players", MAX_PLAYERS);
        if (players != null) players(players);

        JsonArray events = array(required(root, "events", ""), "events", MAX_EVENTS);
        if (events != null) {
            for (int i = 0; i < events.size(); i++) event(events.get(i), "events[" + i + "]");
        }
    }

    private void players(JsonArray players) {
        Set<String> seen = new HashSet<>();
        long values = 0;
        for (int i = 0; i < players.size(); i++) {
            String path = "players[" + i + "]";
            JsonObject p = object(players.get(i), path);
            if (p == null) continue;
            String uuid = string(p, "uuid", path, UUID, 0, 0);
            if (uuid != null && !seen.add(uuid)) fail(path + ".uuid", "the same player is in the batch twice");
            string(p, "name", path, PLAYER_NAME, 1, 32);
            JsonObject stats = object(required(p, "stats", path), path + ".stats");
            if (stats == null) continue;
            for (Map.Entry<String, JsonElement> type : stats.entrySet()) {
                String typePath = path + ".stats." + type.getKey();
                key(type.getKey(), typePath);
                JsonObject ids = object(type.getValue(), typePath);
                if (ids == null) continue;
                for (Map.Entry<String, JsonElement> id : ids.entrySet()) {
                    String idPath = typePath + "." + id.getKey();
                    key(id.getKey(), idPath);
                    integer(id.getValue(), idPath, 0, MAX_VALUE);
                    values++;
                }
            }
        }
        if (values > MAX_VALUES) fail("players", "more than " + MAX_VALUES + " values in one batch");
    }

    private void event(JsonElement el, String path) {
        JsonObject e = object(el, path);
        if (e == null) return;
        JsonElement type = required(e, "type", path);
        if (type == null) return;
        if (!isString(type)) {
            fail(path + ".type", "must be a string");
            return;
        }
        String t = type.getAsString();
        if (t.equals("join") || t.equals("leave")) {
            string(e, "player", path, UUID, 0, 0);
            string(e, "at", path, DATE_TIME, 0, 0);
        } else if (!OTHER_EVENT.matcher(t).matches()) {
            fail(path + ".type", "is not a valid event type");
        }
    }

    private void key(String key, String path) {
        if (key.codePointCount(0, key.length()) > 256 || !STAT_KEY.matcher(key).matches()) {
            fail(path, "stat types and ids are namespaced, like minecraft:stone");
        }
    }

    private JsonElement required(JsonObject o, String name, String parent) {
        JsonElement el = o.get(name);
        if (el == null) fail(join(parent, name), "is required");
        return el;
    }

    private JsonObject object(JsonElement el, String path) {
        if (el == null) return null;
        if (!el.isJsonObject()) {
            fail(path.isEmpty() ? "(batch)" : path, "must be an object");
            return null;
        }
        return el.getAsJsonObject();
    }

    private JsonArray array(JsonElement el, String path, int max) {
        if (el == null) return null;
        if (!el.isJsonArray()) {
            fail(path, "must be a list");
            return null;
        }
        if (el.getAsJsonArray().size() > max) fail(path, "has more than " + max + " entries");
        return el.getAsJsonArray();
    }

    private String string(JsonObject o, String name, String parent, Pattern pattern, int min, int max) {
        String path = join(parent, name);
        JsonElement el = required(o, name, parent);
        if (el == null) return null;
        if (!isString(el)) {
            fail(path, "must be a string");
            return null;
        }
        String s = el.getAsString();
        int length = s.codePointCount(0, s.length());
        if (min > 0 && length < min) fail(path, "is too short");
        if (max > 0 && length > max) fail(path, "is too long");
        if (pattern != null && !pattern.matcher(s).matches()) fail(path, "is not in the right form");
        return s;
    }

    private BigDecimal number(JsonElement el, String path) {
        if (el == null) {
            fail(path, "is required");
            return null;
        }
        if (!(el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber())) {
            fail(path, "must be a number");
            return null;
        }
        return el.getAsBigDecimal();
    }

    private void integer(JsonElement el, String path, long min, long max) {
        if (el == null) return;
        BigDecimal n = number(el, path);
        if (n == null) return;
        if (n.signum() != 0 && n.stripTrailingZeros().scale() > 0) {
            fail(path, "must be a whole number");
        } else if (n.compareTo(BigDecimal.valueOf(min)) < 0 || n.compareTo(BigDecimal.valueOf(max)) > 0) {
            fail(path, "must be from " + min + " to " + max);
        }
    }

    private static boolean isString(JsonElement el) {
        return el.isJsonPrimitive() && ((JsonPrimitive) el).isString();
    }

    private static String join(String parent, String name) {
        return parent.isEmpty() ? name : parent + "." + name;
    }
}
