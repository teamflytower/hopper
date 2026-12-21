package dev.flytower.hopper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Hopper's state on disk: the last seq it cut, the batch in flight (exactly as sent, so a resend
 * is byte for byte the same), and everything pending. Written whole to a temporary file and moved
 * into place, so a crash leaves either the old state or the new one.
 */
public final class StateFile {
    private final Path path;

    public StateFile(Path path) {
        this.path = path;
    }

    /** The batch in flight: its seq, whether it holds events only, and its JSON as sent. */
    record InFlight(long seq, boolean eventsOnly, String json) {}

    record State(long seq, InFlight inFlight, Pending pending) {}

    State load() throws IOException {
        Pending pending = new Pending();
        if (!Files.exists(path)) return new State(0, null, pending);
        JsonObject o = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
        InFlight inFlight = null;
        JsonElement f = o.get("inFlight");
        if (f != null && f.isJsonObject()) {
            JsonObject fo = f.getAsJsonObject();
            inFlight = new InFlight(
                    fo.get("seq").getAsLong(), fo.get("eventsOnly").getAsBoolean(), fo.get("json").getAsString());
        }
        // Saved newest world first; restore() puts each world in front of those already read.
        for (JsonElement el : o.getAsJsonArray("pending")) {
            JsonObject w = el.getAsJsonObject();
            pending.restore(new Batch(
                    0,
                    w.get("world").getAsString(),
                    Instant.EPOCH,
                    BatchJson.readPlayers(w.getAsJsonArray("players")),
                    BatchJson.readEvents(w.getAsJsonArray("events"))));
        }
        return new State(o.get("seq").getAsLong(), inFlight, pending);
    }

    void save(long seq, InFlight inFlight, Pending pending) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("seq", seq);
        if (inFlight != null) {
            JsonObject f = new JsonObject();
            f.addProperty("seq", inFlight.seq());
            f.addProperty("eventsOnly", inFlight.eventsOnly());
            f.addProperty("json", inFlight.json());
            o.add("inFlight", f);
        }
        // Newest world first, because load() restores each world in front of the ones before it.
        JsonArray worlds = new JsonArray();
        var entries = new ArrayList<>(pending.worlds().entrySet());
        Collections.reverse(entries);
        for (var entry : entries) {
            Pending.World w = entry.getValue();
            JsonObject world = new JsonObject();
            world.addProperty("world", entry.getKey());
            world.add("players", BatchJson.players(w.players.entrySet().stream()
                    .map(p -> new PlayerValues(p.getKey(), p.getValue().name, p.getValue().stats))
                    .toList()));
            world.add("events", BatchJson.events(w.events));
            worlds.add(world);
        }
        o.add("pending", worlds);

        Files.createDirectories(path.toAbsolutePath().getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(tmp, BatchJson.toJson(o), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
