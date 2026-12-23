package dev.flytower.hopper;

import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;

/**
 * The collector's rules (format/FORMAT.md, "Rules for collectors"). Single-threaded: the caller
 * runs every method on one thread and calls {@link #step} again at the time it returns.
 *
 * <ul>
 *   <li>Values and events wait in {@link Pending}. A batch is cut from them only when it is sent,
 *       gets the next seq, and never changes after that.
 *   <li>One batch in flight. Nothing else is sent until it is answered.
 *   <li>A lost reply (5xx, timeout, no answer) means the batch may have been applied, so it is
 *       sent again exactly as it was, with backoff.
 *   <li>A problem reply means it wasn't applied: its contents go back to pending and its seq is
 *       spent. {@code invalid} is a bug in Hopper, so that batch is dropped and logged.
 *   <li>Stats sets the pace: each reply's {@code flushAfter} says when values are due again.
 *       Events don't wait for it; a batch of events alone may go every 5 seconds.
 *   <li>The seq, the batch in flight and everything pending are on disk before anything is sent.
 * </ul>
 */
public final class Engine {
    /** {@link #step} returns this when nothing will be due until something new arrives. */
    public static final long IDLE = Long.MAX_VALUE;

    static final long EVENTS_GAP_MS = 5_000;
    static final long DEFAULT_FLUSH_MS = 60_000;
    static final long MAX_BACKOFF_MS = 5 * 60_000;
    static final int MAX_GZIPPED_BYTES = 1024 * 1024;
    static final int MAX_JSON_BYTES = 16 * 1024 * 1024;

    /** Why Hopper stopped sending. It needs the owner, and starts again on a restart or with a new key. */
    public enum Stopped {
        KEY_REFUSED,
        OUTDATED
    }

    private final CollectorInfo collector;
    private final String world;
    private Transport transport;
    private final StateFile file;
    private final Log log;
    private final Supplier<List<PlayerValues>> online;

    private long seq;
    private StateFile.InFlight inFlight;
    private final Pending pending;
    /** What Stats last acknowledged, per player. Not saved: after a restart everything goes again. */
    private final Map<String, Map<String, Map<String, Integer>>> acked = new HashMap<>();

    private long valuesDueAt = 0;
    private long flushMs = DEFAULT_FLUSH_MS;
    private long lastEventsOnlyAt = Long.MIN_VALUE / 2;
    private long retryAt = 0;
    private int failures = 0;
    private int playerLimit = BatchCheck.MAX_PLAYERS;
    private Stopped stopped;
    private boolean dirty;

    /**
     * @param world the id saved in the world folder; values read from now on belong to it
     * @param online reads every online player's values; called on this engine's thread
     */
    public Engine(
            CollectorInfo collector,
            String world,
            Transport transport,
            StateFile file,
            Log log,
            Supplier<List<PlayerValues>> online)
            throws IOException {
        this.collector = collector;
        this.world = world;
        this.transport = transport;
        this.file = file;
        this.log = log;
        this.online = online;
        StateFile.State state = file.load();
        this.seq = state.seq();
        this.inFlight = state.inFlight();
        this.pending = state.pending();
        if (inFlight != null) log.info("Sending batch " + inFlight.seq() + " again, as it was before the restart");
    }

    /** Values just read, such as a leaving player's final ones. */
    public void observe(List<PlayerValues> players) {
        for (PlayerValues p : players) pending.offer(world, p, acked.get(p.uuid()));
        dirty = true;
    }

    public void event(Event event) {
        pending.event(world, event);
        dirty = true;
    }

    /**
     * Sends with a new key from now on, straight away. What was waiting goes too, and everyone's
     * values go again in full, as the key may be for another server that hasn't had them.
     */
    public void reconnect(Transport transport) {
        this.transport = transport;
        if (stopped == Stopped.KEY_REFUSED) stopped = null;
        acked.clear();
        failures = 0;
        retryAt = 0;
        valuesDueAt = 0;
    }

    public Stopped stopped() {
        return stopped;
    }

    /**
     * Does whatever is due at {@code now}: cuts a batch, sends it, handles the reply. Returns when
     * to call again, or {@link #IDLE}. Values are read from the game only when they are due and
     * {@code mayRead} is true (it is false while the server is shutting down, when the caller
     * passes the final values to {@link #observe} itself).
     */
    public long step(long now, boolean mayRead) {
        if (stopped != null) {
            save();
            return IDLE;
        }
        if (inFlight == null) {
            boolean valuesDue = now >= valuesDueAt;
            if (valuesDue && mayRead) observe(online.get());
            boolean cut = false;
            if (valuesDue && !pending.isEmpty()) {
                cut = cut(now, false);
            } else if (pending.hasEvents() && now >= lastEventsOnlyAt + EVENTS_GAP_MS) {
                cut = cut(now, true);
            }
            if (!cut) {
                if (valuesDue) valuesDueAt = now + flushMs; // nothing changed: look again later
                save();
                return nextWake();
            }
        }
        if (now < retryAt) {
            save();
            return retryAt;
        }
        Reply reply = transport.send(gzip(inFlight.json()));
        handle(reply, now);
        save();
        // Answered: step again straight away, in case more is due (the rest of a split batch, or
        // events that came back with a refused one).
        return stopped != null ? IDLE : inFlight != null ? retryAt : now;
    }

    private long nextWake() {
        long wake = valuesDueAt;
        if (pending.hasEvents()) wake = Math.min(wake, lastEventsOnlyAt + EVENTS_GAP_MS);
        return wake;
    }

    /** Cuts the next batch from pending and saves it as in flight. False if there was nothing to cut. */
    private boolean cut(long now, boolean eventsOnly) {
        while (true) {
            Pending.Cut c = pending.take(eventsOnly ? 0 : playerLimit, BatchCheck.MAX_VALUES, BatchCheck.MAX_EVENTS);
            if (c == null) return false;
            Batch batch = new Batch(seq + 1, c.world(), Instant.ofEpochMilli(now), c.players(), c.events());
            String json = BatchJson.encode(batch, collector);
            byte[] raw = json.getBytes(StandardCharsets.UTF_8);
            boolean tooBig = raw.length > MAX_JSON_BYTES || gzip(json).length > MAX_GZIPPED_BYTES;
            if (tooBig && c.players().size() > 1) {
                // Nothing spent: put it back and cut fewer players.
                pending.putBack(c);
                playerLimit = Math.max(1, c.players().size() / 2);
                continue;
            }
            List<String> issues = BatchCheck.issues(JsonParser.parseString(json));
            if (!issues.isEmpty()) {
                log.error("Hopper made a batch Stats would refuse, so it was dropped. Please report this: " + issues);
                dirty = true;
                return false;
            }
            seq = batch.seq();
            inFlight = new StateFile.InFlight(seq, eventsOnly, json);
            if (eventsOnly) lastEventsOnlyAt = now;
            dirty = true;
            // On disk before it is sent: a seq is never sent with two different contents.
            save();
            return true;
        }
    }

    private void handle(Reply reply, long now) {
        dirty = true;
        switch (reply) {
            case Reply.Accepted a when a.seq() == inFlight.seq() -> {
                acknowledge(BatchJson.decode(inFlight.json()));
                inFlight = null;
                failures = 0;
                retryAt = 0;
                flushMs = Math.max(0, a.flushAfter()) * 1000;
                valuesDueAt = now + flushMs;
            }
            case Reply.Accepted a -> lost(now, "a reply for batch " + a.seq() + " while batch " + inFlight.seq() + " was out");
            case Reply.Problem p -> problem(p, now);
            case Reply.Lost l -> lost(now, l.why());
        }
    }

    private void problem(Reply.Problem p, long now) {
        Batch batch = BatchJson.decode(inFlight.json());
        boolean eventsOnly = inFlight.eventsOnly();
        inFlight = null;
        failures = 0;
        retryAt = 0;
        if (p.type().equals("invalid")) {
            log.error("Stats refused batch " + batch.seq() + " as invalid, so it was dropped. Please report this: " + p.body());
            return;
        }
        // Not applied: back to pending, merged with anything newer. Its seq is spent.
        pending.restore(batch);
        long wait = p.flushAfter() != null ? p.flushAfter() * 1000 : DEFAULT_FLUSH_MS;
        switch (p.type()) {
            case "too-early" -> {
                // Events wait only as long as Stats asks, not a whole gap: the gap is timed from
                // when Stats received the last one, so a refusal is usually off by a moment.
                if (eventsOnly) {
                    long eventsWait = p.flushAfter() != null ? p.flushAfter() * 1000 : EVENTS_GAP_MS;
                    lastEventsOnlyAt = now + eventsWait - EVENTS_GAP_MS;
                } else {
                    valuesDueAt = now + wait;
                }
            }
            case "too-large" -> {
                playerLimit = Math.max(1, batch.players().size() / 2);
                log.warn("Batch " + batch.seq() + " was too large for Stats; sending smaller ones");
            }
            case "unauthorised" -> {
                stopped = Stopped.KEY_REFUSED;
                log.error("Stats refused Hopper's server key, so Hopper has stopped sending. Get a setup code"
                        + " from your server's page at stats.flytower.dev/manage, then type /stats setup and the"
                        + " code. Nothing is lost.");
            }
            case "collector-outdated" -> {
                stopped = Stopped.OUTDATED;
                log.error("Stats no longer accepts this version of Hopper (" + collector.version()
                        + "). Please update it, then restart the server. Nothing is lost.");
            }
            default -> {
                valuesDueAt = now + wait;
                lastEventsOnlyAt = now;
                log.warn("Stats answered batch " + batch.seq() + " with " + p.status() + " " + p.type()
                        + "; trying again later");
            }
        }
    }

    private void lost(long now, String why) {
        failures++;
        long backoff = Math.min(MAX_BACKOFF_MS, 1000L << Math.min(failures, 20));
        retryAt = now + backoff / 2 + ThreadLocalRandom.current().nextLong(backoff / 2 + 1);
        if (failures == 1 || failures % 10 == 0) {
            log.warn("No answer from Stats for batch " + inFlight.seq() + " (" + why + "); sending it again"
                    + " unchanged. Nothing is lost.");
        }
    }

    private void acknowledge(Batch batch) {
        for (PlayerValues p : batch.players()) {
            Map<String, Map<String, Integer>> mine = acked.computeIfAbsent(p.uuid(), k -> new TreeMap<>());
            p.stats().forEach((type, ids) -> mine.computeIfAbsent(type, k -> new TreeMap<>()).putAll(ids));
        }
    }

    /** Forgets a player's acknowledged values once they've left and their last values are pending. */
    public void forget(String uuid) {
        acked.remove(uuid);
    }

    private void save() {
        if (!dirty) return;
        try {
            file.save(seq, inFlight, pending);
            dirty = false;
        } catch (IOException e) {
            throw new UncheckedIOException("Couldn't save Hopper's state", e);
        }
    }

    static byte[] gzip(String json) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(json.getBytes(StandardCharsets.UTF_8));
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // For tests.
    long seq() {
        return seq;
    }

    boolean inFlight() {
        return inFlight != null;
    }
}
