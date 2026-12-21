package dev.flytower.hopper.fabric;

import dev.flytower.hopper.PlayerValues;
import dev.flytower.hopper.fabric.mixin.StatsCounterAccessor;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;

/**
 * Reads a player's counters live, named exactly as the game names them in its stats files:
 * {@code minecraft:mined} then {@code minecraft:stone}. Modded stats keep their own namespace.
 * Call on the server thread.
 */
final class StatsReader {
    private StatsReader() {}

    static PlayerValues read(ServerPlayer player) {
        Map<String, Map<String, Integer>> stats = new TreeMap<>();
        Object2IntMap<Stat<?>> counters = ((StatsCounterAccessor) player.getStats()).hopper$stats();
        synchronized (counters) {
            for (Object2IntMap.Entry<Stat<?>> entry : counters.object2IntEntrySet()) {
                int value = entry.getIntValue();
                if (value < 0) continue;
                Stat<?> stat = entry.getKey();
                var type = BuiltInRegistries.STAT_TYPE.getKey(stat.getType());
                String id = id(stat);
                if (type == null || id == null) continue;
                stats.computeIfAbsent(type.toString(), k -> new TreeMap<>()).put(id, value);
            }
        }
        return new PlayerValues(player.getUUID().toString(), player.getName().getString(), stats);
    }

    private static <T> String id(Stat<T> stat) {
        var key = stat.getType().getRegistry().getKey(stat.getValue());
        return key == null ? null : key.toString();
    }
}
