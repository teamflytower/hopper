package dev.flytower.hopper;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Batches to and from JSON, in format 1 (format/FORMAT.md). */
public final class BatchJson {
    public static final int FORMAT = 1;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private BatchJson() {}

    /** UTC with milliseconds and a {@code Z}, as Stats expects. */
    public static String time(Instant at) {
        return TIME.format(at);
    }

    public static String encode(Batch batch, CollectorInfo collector) {
        return GSON.toJson(toJson(batch, collector));
    }

    public static JsonObject toJson(Batch batch, CollectorInfo collector) {
        JsonObject c = new JsonObject();
        c.addProperty("instance", collector.instance());
        c.addProperty("seq", batch.seq());
        c.addProperty("name", collector.name());
        c.addProperty("version", collector.version());
        c.addProperty("minecraft", collector.minecraft());
        c.addProperty("onlineMode", collector.onlineMode());

        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.add("collector", c);
        root.addProperty("world", batch.world());
        root.addProperty("sentAt", time(batch.sentAt()));
        root.add("players", players(batch.players()));
        root.add("events", events(batch.events()));
        return root;
    }

    static JsonArray players(List<PlayerValues> players) {
        JsonArray out = new JsonArray();
        for (PlayerValues p : players) {
            JsonObject stats = new JsonObject();
            p.stats().forEach((type, ids) -> {
                JsonObject values = new JsonObject();
                ids.forEach(values::addProperty);
                stats.add(type, values);
            });
            JsonObject player = new JsonObject();
            player.addProperty("uuid", p.uuid());
            player.addProperty("name", p.name());
            player.add("stats", stats);
            out.add(player);
        }
        return out;
    }

    static JsonArray events(List<Event> events) {
        JsonArray out = new JsonArray();
        for (Event e : events) {
            JsonObject event = new JsonObject();
            event.addProperty("type", e.type());
            event.addProperty("player", e.player());
            event.addProperty("at", time(e.at()));
            out.add(event);
        }
        return out;
    }

    /**
     * Reads back a batch Hopper wrote, such as one in flight when a problem reply hands its
     * contents back to pending. Events of types Hopper doesn't send are left out.
     */
    public static Batch decode(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        return new Batch(
                root.getAsJsonObject("collector").get("seq").getAsLong(),
                root.get("world").getAsString(),
                Instant.parse(root.get("sentAt").getAsString()),
                readPlayers(root.getAsJsonArray("players")),
                readEvents(root.getAsJsonArray("events")));
    }

    static List<PlayerValues> readPlayers(JsonArray array) {
        List<PlayerValues> players = new ArrayList<>();
        for (JsonElement el : array) {
            JsonObject p = el.getAsJsonObject();
            Map<String, Map<String, Integer>> stats = new LinkedHashMap<>();
            for (var type : p.getAsJsonObject("stats").entrySet()) {
                Map<String, Integer> ids = new LinkedHashMap<>();
                for (var id : type.getValue().getAsJsonObject().entrySet()) {
                    ids.put(id.getKey(), id.getValue().getAsInt());
                }
                stats.put(type.getKey(), ids);
            }
            players.add(new PlayerValues(p.get("uuid").getAsString(), p.get("name").getAsString(), stats));
        }
        return players;
    }

    static List<Event> readEvents(JsonArray array) {
        List<Event> events = new ArrayList<>();
        for (JsonElement el : array) {
            JsonObject e = el.getAsJsonObject();
            String type = e.get("type").getAsString();
            if (!type.equals("join") && !type.equals("leave")) continue;
            events.add(new Event(type, e.get("player").getAsString(), Instant.parse(e.get("at").getAsString())));
        }
        return events;
    }

    static String toJson(JsonElement el) {
        return GSON.toJson(el);
    }
}
