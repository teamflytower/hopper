package dev.flytower.hopper;

import java.time.Instant;
import java.util.List;

/** One batch, as sent: its seq, the world its values come from, the players and the events. */
public record Batch(long seq, String world, Instant sentAt, List<PlayerValues> players, List<Event> events) {
    public Batch {
        players = List.copyOf(players);
        events = List.copyOf(events);
    }

    public int valueCount() {
        return players.stream().mapToInt(PlayerValues::count).sum();
    }

    /** A batch with events and no values, which Stats accepts at any time. */
    public boolean eventsOnly() {
        return players.isEmpty();
    }
}
