package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** Replays format/fixtures, the batches Stats itself is tested with, through Hopper's own code. */
class FormatFixturesTest {
    static final CollectorInfo FIXTURE_COLLECTOR =
            new CollectorInfo("0f6c1d2e-7a54-4c1b-9a43-3d2f8e1b6c70", "hopper-fabric", "1.0.0", "26.1", true);

    static Path fixtures() {
        return Path.of(System.getProperty("fixtures", "../format/fixtures"));
    }

    static JsonObject read(Path file) {
        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static List<Path> all() throws IOException {
        try (Stream<Path> files = Files.list(fixtures())) {
            return files.filter(f -> f.toString().endsWith(".json")).sorted().toList();
        }
    }

    /** Hopper's check agrees with Stats about every fixture. */
    @TestFactory
    Stream<DynamicTest> checksEveryFixtureAsStatsDoes() throws IOException {
        List<Path> files = all();
        assertFalse(files.isEmpty(), "no fixtures in " + fixtures());
        return files.stream().map(f -> DynamicTest.dynamicTest(f.getFileName().toString(), () -> {
            JsonObject fixture = read(f);
            List<String> issues = BatchCheck.issues(fixture.get("batch"));
            assertEquals(fixture.get("valid").getAsBoolean(), issues.isEmpty(),
                    fixture.get("description").getAsString() + " " + issues);
        }));
    }

    /** Every valid fixture Hopper could have sent reads in and writes out unchanged. */
    @TestFactory
    Stream<DynamicTest> encodesValidFixturesExactly() throws IOException {
        return all().stream()
                .filter(f -> read(f).get("valid").getAsBoolean())
                .map(f -> DynamicTest.dynamicTest(f.getFileName().toString(), () -> {
                    JsonObject batch = read(f).getAsJsonObject("batch");
                    if (!onlyWhatHopperSends(batch)) return;
                    JsonObject c = batch.getAsJsonObject("collector");
                    CollectorInfo collector = new CollectorInfo(
                            c.get("instance").getAsString(),
                            c.get("name").getAsString(),
                            c.get("version").getAsString(),
                            c.get("minecraft").getAsString(),
                            c.get("onlineMode").getAsBoolean());
                    String json = BatchJson.encode(BatchJson.decode(batch.toString()), collector);
                    assertEquals(batch, JsonParser.parseString(json));
                    assertTrue(BatchCheck.issues(JsonParser.parseString(json)).isEmpty());
                }));
    }

    /** Hopper's own model, written out, gives the fixture Stats documents as its example. */
    @Test
    void writesTheDocumentedExample() {
        Batch batch = new Batch(
                4182,
                "b7e1c0a4-2f6d-4f0e-8c55-91a7d3e2f104",
                Instant.parse("2026-12-21T15:04:05.123Z"),
                List.of(
                        new PlayerValues("069a79f4-44e9-4726-a5be-fca90e38aaf5", "Notch", Map.of(
                                "minecraft:mined", Map.of("minecraft:diamond_ore", 15, "minecraft:stone", 2048),
                                "minecraft:custom", Map.of("minecraft:play_time", 3528000, "minecraft:walk_one_cm", 912345))),
                        new PlayerValues("853c80ef-3c37-49fd-aa49-938b674adae6", "Alex",
                                Map.of("minecraft:killed", Map.of("minecraft:zombie", 3)))),
                List.of(
                        Event.join("853c80ef-3c37-49fd-aa49-938b674adae6", Instant.parse("2026-12-21T15:03:58Z")),
                        Event.leave("069a79f4-44e9-4726-a5be-fca90e38aaf5", Instant.parse("2026-12-21T15:04:01.500Z"))));
        JsonElement expected = read(fixtures().resolve("valid-full.json")).get("batch");
        assertEquals(expected, JsonParser.parseString(BatchJson.encode(batch, FIXTURE_COLLECTOR)));
    }

    /** No fields or event types Hopper doesn't write itself. */
    private static boolean onlyWhatHopperSends(JsonObject batch) {
        if (batch.keySet().size() != 6) return false;
        JsonArray events = batch.getAsJsonArray("events");
        for (JsonElement e : events) {
            String type = e.getAsJsonObject().get("type").getAsString();
            if (!type.equals("join") && !type.equals("leave")) return false;
        }
        return true;
    }
}
