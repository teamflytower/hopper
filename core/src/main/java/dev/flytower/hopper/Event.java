package dev.flytower.hopper;

import java.time.Instant;

/** A {@code join} or {@code leave}, with the player's UUID and when it happened. */
public record Event(String type, String player, Instant at) {
    public static Event join(String player, Instant at) {
        return new Event("join", player, at);
    }

    public static Event leave(String player, Instant at) {
        return new Event("leave", player, at);
    }
}
