package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The collector rules in format/FORMAT.md, one by one. */
class EngineTest {
    static final String WORLD = "b7e1c0a4-2f6d-4f0e-8c55-91a7d3e2f104";
    static final String NOTCH = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
    static final String ALEX = "853c80ef-3c37-49fd-aa49-938b674adae6";
    static final CollectorInfo COLLECTOR = FormatFixturesTest.FIXTURE_COLLECTOR;

    @TempDir
    Path dir;

    /** Answers queued by the test, and every body sent, unzipped. */
    final Deque<Reply> answers = new ArrayDeque<>();
    final List<String> sent = new ArrayList<>();
    final List<byte[]> sentBytes = new ArrayList<>();
    final Transport transport = body -> {
        sentBytes.add(body);
        String json = gunzip(body);
        sent.add(json);
        // Every batch Hopper sends passes the same check Stats makes.
        List<String> issues = BatchCheck.issues(JsonParser.parseString(json));
        assertTrue(issues.isEmpty(), issues.toString());
        Reply next = answers.poll();
        return next != null ? next : new Reply.Accepted(BatchJson.decode(json).seq(), 60, false);
    };

    /** What the game holds now, per player. */
    final Map<String, Map<String, Map<String, Integer>>> game = new TreeMap<>();
    final List<String> logged = new ArrayList<>();
    final Log log = new Log() {
        public void info(String m) {
            logged.add(m);
        }

        public void warn(String m) {
            logged.add(m);
        }

        public void error(String m, Throwable t) {
            logged.add(m);
        }
    };

    Engine engine;
    long now = 1_000_000;

    @BeforeEach
    void start() throws IOException {
        engine = newEngine(WORLD);
    }

    Engine newEngine(String world) throws IOException {
        return new Engine(COLLECTOR, world, transport, new StateFile(dir.resolve("state.json")), log, this::online);
    }

    List<PlayerValues> online() {
        List<PlayerValues> out = new ArrayList<>();
        game.forEach((uuid, stats) -> out.add(new PlayerValues(uuid, uuid.equals(NOTCH) ? "Notch" : "Alex", stats)));
        return out;
    }

    void set(String uuid, String stat, int value) {
        game.computeIfAbsent(uuid, k -> new TreeMap<>())
                .computeIfAbsent("minecraft:custom", k -> new TreeMap<>())
                .put(stat, value);
    }

    long step() {
        return engine.step(now, true);
    }

    Batch last() {
        return BatchJson.decode(sent.getLast());
    }

    static Map<String, Integer> custom(Batch b, String uuid) {
        return b.players().stream()
                .filter(p -> p.uuid().equals(uuid))
                .findFirst()
                .map(p -> p.stats().getOrDefault("minecraft:custom", Map.of()))
                .orElse(null);
    }

    static String gunzip(byte[] body) {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static Reply.Problem problem(String type, int status, Long flushAfter) {
        return new Reply.Problem(type, status, type, flushAfter, "{}");
    }

    @Test
    void sendsEveryValueFirstThenOnlyWhatChanged() {
        set(NOTCH, "minecraft:jump", 4);
        set(NOTCH, "minecraft:play_time", 100);
        long wake = step();
        assertEquals(1, sent.size());
        assertEquals(1, last().seq());
        assertEquals(Map.of("minecraft:jump", 4, "minecraft:play_time", 100), custom(last(), NOTCH));
        assertEquals(now, wake); // answered: look again straight away, which waits for the pace

        assertEquals(now + 60_000, step());
        assertEquals(1, sent.size());

        set(NOTCH, "minecraft:play_time", 200);
        now += 60_000;
        step();
        assertEquals(2, sent.size());
        assertEquals(2, last().seq());
        assertEquals(Map.of("minecraft:play_time", 200), custom(last(), NOTCH));
    }

    @Test
    void sendsNothingWhenNothingChanged() {
        set(NOTCH, "minecraft:jump", 4);
        step();
        now += 60_000;
        assertEquals(now + 60_000, step());
        assertEquals(1, sent.size());
    }

    @Test
    void followsThePaceStatsSets() {
        set(NOTCH, "minecraft:jump", 1);
        answers.add(new Reply.Accepted(1, 600, false));
        step();
        assertEquals(now + 600_000, step());
    }

    @Test
    void resendsTheSameBatchAfterALostReply() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(new Reply.Lost("timeout"));
        long retry = step();
        assertTrue(retry > now);
        assertTrue(engine.inFlight());

        // New values while it's out stay pending: one batch in flight, and it never changes.
        set(NOTCH, "minecraft:jump", 9);
        set(ALEX, "minecraft:jump", 1);
        assertEquals(retry, step());
        assertEquals(1, sent.size());

        now = retry;
        step();
        assertEquals(2, sent.size());
        assertArrayEquals(sentBytes.get(0), sentBytes.get(1));
        assertEquals(1, last().seq());
    }

    @Test
    void backsOffWhileReplysAreLost() {
        set(NOTCH, "minecraft:jump", 4);
        long previousGap = 0;
        for (int i = 0; i < 12; i++) {
            answers.add(new Reply.Lost("down"));
            long retry = step();
            long gap = retry - now;
            assertTrue(gap <= Engine.MAX_BACKOFF_MS);
            if (i > 0 && i < 6) assertTrue(gap >= previousGap / 2, "backoff shrank");
            previousGap = gap;
            now = retry;
        }
        assertEquals(12, sent.size());
        assertEquals(1, sent.stream().distinct().count());
    }

    /** Applied, but the reply was lost: the resend gets "duplicate" and counts as acknowledged. */
    @Test
    void aDuplicateReplyAcknowledgesTheBatch() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(new Reply.Lost("reply lost"));
        now = step();
        answers.add(new Reply.Accepted(1, 60, true));
        step();
        assertFalse(engine.inFlight());

        set(NOTCH, "minecraft:play_time", 5);
        now += 60_000;
        step();
        assertEquals(2, last().seq());
        assertEquals(Map.of("minecraft:play_time", 5), custom(last(), NOTCH));
    }

    /** Applied, reply lost, and then the key is revoked: nothing is lost or counted twice. */
    @Test
    void appliedThenReplyLostThenAProblem() {
        set(NOTCH, "minecraft:jump", 4);
        engine.event(Event.join(NOTCH, Instant.ofEpochMilli(now)));
        answers.add(new Reply.Lost("reply lost"));
        now = step();
        answers.add(problem("unauthorised", 401, null));
        assertEquals(Engine.IDLE, step());
        assertEquals(Engine.Stopped.KEY_REFUSED, engine.stopped());
        assertEquals(2, sent.size());
        // Back to pending, so after a restart with a working key it goes again, under a new seq.
        // Stats ignores the join it already has (same player, type and at).
    }

    /** /stats setup, after the key was refused or while all is well. */
    @Test
    void aNewKeySendsEverythingStraightAway() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(problem("unauthorised", 401, null));
        assertEquals(Engine.IDLE, step());
        int[] elsewhere = {0};
        engine.reconnect(body -> {
            elsewhere[0]++;
            return transport.send(body);
        });
        step();
        assertNull(engine.stopped());
        assertEquals(2, last().seq());
        assertEquals(Map.of("minecraft:jump", 4), custom(last(), NOTCH));

        // Not due for a minute and nothing has changed, but this key's server may have none of it.
        engine.reconnect(transport);
        step();
        assertEquals(3, last().seq());
        assertEquals(Map.of("minecraft:jump", 4), custom(last(), NOTCH));
        assertEquals(1, elsewhere[0]);
    }

    @Test
    void aProblemReturnsContentsToPendingAndSpendsTheSeq() {
        set(NOTCH, "minecraft:jump", 4);
        set(NOTCH, "minecraft:play_time", 100);
        answers.add(problem("too-early", 429, 30L));
        step();
        assertFalse(engine.inFlight());
        long wake = step();
        assertEquals(now + 30_000, wake);

        // Newer values merge with the returned ones, and the newest wins.
        set(NOTCH, "minecraft:play_time", 160);
        now = wake;
        step();
        Batch b = last();
        assertEquals(2, b.seq()); // seq 1 is spent: gaps are fine
        assertEquals(Map.of("minecraft:jump", 4, "minecraft:play_time", 160), custom(b, NOTCH));
    }

    @Test
    void eventsFromARefusedBatchGoAtOnce() {
        set(NOTCH, "minecraft:jump", 4);
        engine.event(Event.join(NOTCH, Instant.ofEpochMilli(now)));
        answers.add(problem("too-early", 429, 30L));
        step();
        step();
        assertEquals(2, sent.size());
        assertTrue(last().eventsOnly());
        assertEquals(2, last().seq());
        assertEquals(1, last().events().size());
    }

    @Test
    void refusedEventsWaitOnlyAsLongAsStatsAsks() {
        set(NOTCH, "minecraft:jump", 4);
        step(); // values sent, so the next batch is events alone
        engine.event(Event.join(NOTCH, Instant.ofEpochMilli(now)));
        answers.add(problem("too-early", 429, 1L));
        step();
        assertTrue(BatchJson.decode(sent.getLast()).eventsOnly());
        assertFalse(engine.inFlight());
        // Not a whole 5 second gap: Stats said one second.
        assertEquals(now + 1_000, step());
        now += 1_000;
        step();
        assertEquals(3, sent.size());
        assertTrue(last().eventsOnly());
        assertEquals(1, last().events().size());
    }

    @Test
    void anInvalidBatchIsDroppedAndLogged() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(problem("invalid", 422, null));
        step();
        assertFalse(engine.inFlight());
        assertTrue(logged.stream().anyMatch(m -> m.contains("invalid")));
        // Never acknowledged, so the values go again in a new batch.
        now += 60_000;
        step();
        assertEquals(2, last().seq());
    }

    @Test
    void stopsWhenTheCollectorIsOutdated() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(problem("collector-outdated", 426, null));
        assertEquals(Engine.IDLE, step());
        assertEquals(Engine.Stopped.OUTDATED, engine.stopped());
        now += 600_000;
        engine.step(now, true);
        assertEquals(1, sent.size());
    }

    @Test
    void splitsByPlayerWhenTooLarge() {
        set(NOTCH, "minecraft:jump", 4);
        set(ALEX, "minecraft:jump", 2);
        answers.add(problem("too-large", 413, null));
        step();
        step();
        assertEquals(2, sent.size());
        Batch smaller = last();
        assertEquals(1, smaller.players().size());
        assertEquals(2, smaller.seq());
    }

    @Test
    void splitsBeforeSendingWhenOverTheLimits() throws IOException {
        // 1,001 players: more than a batch may hold.
        for (int i = 0; i <= 1000; i++) {
            set(String.format("00000000-0000-4000-8000-%012d", i), "minecraft:jump", i);
        }
        engine = new Engine(COLLECTOR, WORLD, transport, new StateFile(dir.resolve("big.json")), log, () ->
                game.entrySet().stream().map(e -> new PlayerValues(e.getKey(), "Player", e.getValue())).toList());
        step();
        assertEquals(1000, last().players().size());
        // The rest waits for the pace, as any values do.
        now += 60_000;
        step();
        assertEquals(1, last().players().size());
    }

    @Test
    void eventsDontWaitForThePaceButComeAtMostEveryFiveSeconds() {
        set(NOTCH, "minecraft:jump", 4);
        step();
        step(); // values now due in 60 seconds

        set(NOTCH, "minecraft:jump", 5);
        engine.event(Event.leave(NOTCH, Instant.ofEpochMilli(now)));
        now += 1000;
        long wake = step();
        Batch b = last();
        assertTrue(b.eventsOnly());
        assertEquals(1, b.events().size());

        engine.event(Event.join(ALEX, Instant.ofEpochMilli(now)));
        wake = step();
        assertEquals(now + 5000, wake);
        assertEquals(2, sent.size());
        now = wake;
        step();
        assertEquals(3, sent.size());
        assertTrue(last().eventsOnly());
    }

    @Test
    void anEventsOnlyBatchCanGoWhileValuesArePending() {
        set(NOTCH, "minecraft:jump", 4);
        step();
        step();
        // A leaving player's last values are pending, but values aren't due yet.
        engine.observe(List.of(new PlayerValues(NOTCH, "Notch", Map.of("minecraft:custom", Map.of("minecraft:jump", 7)))));
        engine.event(Event.leave(NOTCH, Instant.ofEpochMilli(now)));
        game.clear();
        step();
        assertTrue(last().eventsOnly());
        // The values go with the next values batch.
        now += 60_000;
        step();
        assertEquals(Map.of("minecraft:jump", 7), custom(last(), NOTCH));
    }

    @Test
    void keepsPendingAndTheBatchInFlightAcrossARestart() throws IOException {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(new Reply.Lost("down"));
        long retry = step();
        engine.event(Event.join(ALEX, Instant.ofEpochMilli(now)));
        engine.observe(List.of(new PlayerValues(ALEX, "Alex", Map.of("minecraft:custom", Map.of("minecraft:jump", 2)))));
        step(); // saves

        game.clear(); // nobody online after the restart
        engine = newEngine(WORLD);
        assertTrue(engine.inFlight());
        now = retry;
        step();
        assertArrayEquals(sentBytes.get(0), sentBytes.get(1));

        // The join goes at once; Alex's values when values are next due.
        step();
        assertTrue(last().eventsOnly());
        assertEquals(2, last().seq());
        now += 60_000;
        step();
        assertEquals(3, last().seq());
        assertEquals(Map.of("minecraft:jump", 2), custom(last(), ALEX));
    }

    @Test
    void neverReusesASeqAfterARestart() throws IOException {
        set(NOTCH, "minecraft:jump", 4);
        step();
        engine = newEngine(WORLD);
        set(NOTCH, "minecraft:jump", 5);
        step();
        assertEquals(2, last().seq());
    }

    @Test
    void sendsTheOldWorldsLeftoversBeforeTheNewWorld() throws IOException {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(problem("too-early", 429, 60L));
        step();

        String newWorld = "11111111-2222-4333-8444-555555555555";
        engine = newEngine(newWorld);
        set(NOTCH, "minecraft:jump", 1);
        now += 60_000;
        step();
        assertEquals(WORLD, last().world());
        assertEquals(Map.of("minecraft:jump", 4), custom(last(), NOTCH));
        now += 60_000;
        step();
        assertEquals(newWorld, last().world());
        assertEquals(Map.of("minecraft:jump", 1), custom(last(), NOTCH));
    }

    @Test
    void aValueBackAtItsAcknowledgedValueIsNoLongerPending() {
        set(NOTCH, "minecraft:jump", 4);
        step();
        engine.observe(List.of(new PlayerValues(NOTCH, "Notch", Map.of("minecraft:custom", Map.of("minecraft:jump", 6)))));
        engine.observe(List.of(new PlayerValues(NOTCH, "Notch", Map.of("minecraft:custom", Map.of("minecraft:jump", 4)))));
        now += 60_000;
        step();
        assertEquals(1, sent.size());
    }

    @Test
    void aReplyForAnotherSeqIsTreatedAsLost() {
        set(NOTCH, "minecraft:jump", 4);
        answers.add(new Reply.Accepted(99, 60, false));
        step();
        assertTrue(engine.inFlight());
        assertNull(answers.peek());
    }
}
