package dev.flytower.hopper;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What is waiting to be sent: the newest value of each stat that differs from what Stats last
 * acknowledged, and every event, kept per world. A world's leftovers go before a newer world's,
 * so nothing from a replaced world is lost.
 */
final class Pending {
    /** Per world, oldest first. */
    private final LinkedHashMap<String, World> worlds = new LinkedHashMap<>();

    static final class World {
        /** Per player UUID, in the order they were first seen. */
        final LinkedHashMap<String, Player> players = new LinkedHashMap<>();
        final List<Event> events = new ArrayList<>();

        boolean isEmpty() {
            return players.isEmpty() && events.isEmpty();
        }
    }

    static final class Player {
        String name;
        final TreeMap<String, Map<String, Integer>> stats = new TreeMap<>();

        Player(String name) {
            this.name = name;
        }

        int count() {
            return stats.values().stream().mapToInt(Map::size).sum();
        }
    }

    /** What one cut takes. */
    record Cut(String world, List<PlayerValues> players, List<Event> events) {}

    private World world(String id) {
        return worlds.computeIfAbsent(id, k -> new World());
    }

    /**
     * A player's values as the game has them now. Any that differ from the acknowledged values
     * become pending, replacing an older pending value; any that match are no longer pending.
     */
    void offer(String world, PlayerValues now, Map<String, Map<String, Integer>> acked) {
        World w = world(world);
        Player p = w.players.get(now.uuid());
        for (var type : now.stats().entrySet()) {
            Map<String, Integer> ackedIds = acked == null ? null : acked.get(type.getKey());
            for (var id : type.getValue().entrySet()) {
                Integer last = ackedIds == null ? null : ackedIds.get(id.getKey());
                if (last != null && last.equals(id.getValue())) {
                    if (p != null) remove(p, type.getKey(), id.getKey());
                } else {
                    if (p == null) {
                        p = new Player(now.name());
                        w.players.put(now.uuid(), p);
                    }
                    p.stats.computeIfAbsent(type.getKey(), k -> new TreeMap<>()).put(id.getKey(), id.getValue());
                }
            }
        }
        if (p != null) {
            p.name = now.name();
            if (p.stats.isEmpty()) w.players.remove(now.uuid());
        }
        tidy();
    }

    private static void remove(Player p, String type, String id) {
        Map<String, Integer> ids = p.stats.get(type);
        if (ids == null) return;
        ids.remove(id);
        if (ids.isEmpty()) p.stats.remove(type);
    }

    void event(String world, Event event) {
        world(world).events.add(event);
    }

    /**
     * A refused batch's contents, back to pending. Anything newer that is already pending wins;
     * the batch's events go before the newer ones.
     */
    void restore(Batch batch) {
        if (!worlds.containsKey(batch.world())) {
            // Older than anything pending, so its world goes first.
            LinkedHashMap<String, World> rest = new LinkedHashMap<>(worlds);
            worlds.clear();
            worlds.put(batch.world(), new World());
            worlds.putAll(rest);
        }
        World w = worlds.get(batch.world());
        for (PlayerValues pv : batch.players()) {
            Player p = w.players.computeIfAbsent(pv.uuid(), k -> new Player(pv.name()));
            pv.stats().forEach((type, ids) -> {
                Map<String, Integer> pending = p.stats.computeIfAbsent(type, k -> new TreeMap<>());
                ids.forEach(pending::putIfAbsent);
            });
        }
        w.events.addAll(0, batch.events());
    }

    boolean isEmpty() {
        return worlds.values().stream().allMatch(World::isEmpty);
    }

    boolean hasEvents() {
        return worlds.values().stream().anyMatch(w -> !w.events.isEmpty());
    }

    /**
     * Takes a batch's worth, all from one world, oldest world first. With {@code maxPlayers} of 0
     * it takes events only. A player's values are never split across batches.
     */
    Cut take(int maxPlayers, int maxValues, int maxEvents) {
        for (var entry : worlds.entrySet()) {
            World w = entry.getValue();
            boolean useful = maxPlayers == 0 ? !w.events.isEmpty() : !w.isEmpty();
            if (!useful) continue;

            List<PlayerValues> players = new ArrayList<>();
            int values = 0;
            Iterator<Map.Entry<String, Player>> it = w.players.entrySet().iterator();
            while (maxPlayers > 0 && players.size() < maxPlayers && it.hasNext()) {
                Map.Entry<String, Player> p = it.next();
                int count = p.getValue().count();
                if (!players.isEmpty() && values + count > maxValues) break;
                players.add(new PlayerValues(p.getKey(), p.getValue().name, p.getValue().stats));
                values += count;
                it.remove();
            }

            int n = Math.min(maxEvents, w.events.size());
            List<Event> events = new ArrayList<>(w.events.subList(0, n));
            w.events.subList(0, n).clear();

            String world = entry.getKey();
            tidy();
            return new Cut(world, players, events);
        }
        return null;
    }

    /** Puts back a cut that was never sent, as it was. */
    void putBack(Cut cut) {
        restore(new Batch(0, cut.world(), java.time.Instant.EPOCH, cut.players(), cut.events()));
    }

    /** Every world's pending values and events, for saving. */
    Map<String, World> worlds() {
        return worlds;
    }

    /** Drops empty worlds, keeping the order of the rest. */
    private void tidy() {
        worlds.values().removeIf(World::isEmpty);
    }
}
