package dev.flytower.hopper;

import java.util.Map;
import java.util.TreeMap;

/**
 * One player's current counter values, shaped like the {@code stats} object the game saves:
 * stat type, then stat id, then the value. For example {@code minecraft:mined} then
 * {@code minecraft:stone} then {@code 2048}.
 */
public record PlayerValues(String uuid, String name, Map<String, Map<String, Integer>> stats) {
    public PlayerValues {
        stats = copy(stats);
    }

    /** A sorted, deep copy, so a batch's JSON is the same however the values were gathered. */
    static TreeMap<String, Map<String, Integer>> copy(Map<String, Map<String, Integer>> stats) {
        TreeMap<String, Map<String, Integer>> out = new TreeMap<>();
        stats.forEach((type, ids) -> {
            if (!ids.isEmpty()) out.put(type, new TreeMap<>(ids));
        });
        return out;
    }

    public int count() {
        return stats.values().stream().mapToInt(Map::size).sum();
    }
}
