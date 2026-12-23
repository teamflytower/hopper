package dev.flytower.hopper.fabric;

import dev.flytower.hopper.CollectorInfo;
import dev.flytower.hopper.Engine;
import dev.flytower.hopper.Hiding;
import dev.flytower.hopper.Hopper;
import dev.flytower.hopper.HttpTransport;
import dev.flytower.hopper.Ids;
import dev.flytower.hopper.Linking;
import dev.flytower.hopper.Log;
import dev.flytower.hopper.PlayerValues;
import dev.flytower.hopper.Settings;
import dev.flytower.hopper.StateFile;
import dev.flytower.hopper.fabric.mixin.StatsCounterAccessor;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where the game's hooks (the mixins) meet Hopper. Everything here runs on the server thread and
 * returns at once: reading the counters is all it does there, and sending happens on Hopper's own
 * thread.
 */
public final class HopperFabric {
    static final String MOD_ID = "flytower-hopper";
    static final String COLLECTOR = "hopper-fabric";
    /** The world's id file. Any collector for this world reads the same one. */
    static final String WORLD_ID_FILE = "flytower-stats-world";

    private static final Logger LOGGER = LoggerFactory.getLogger("Hopper");
    private static final boolean SMOKE = Boolean.getBoolean("hopper.smoke");
    private static final Log LOG = new Log() {
        @Override
        public void info(String message) {
            LOGGER.info(message);
        }

        @Override
        public void warn(String message) {
            LOGGER.warn(message);
        }

        @Override
        public void error(String message, Throwable cause) {
            LOGGER.error(message, cause);
        }
    };

    private static Hopper hopper;
    private static Hiding hiding;
    private static Linking linking;

    private HopperFabric() {}

    public static void started(MinecraftServer server) {
        try {
            Path config = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
            Settings settings = Settings.load(config.resolve("hopper.properties"));
            String world = Ids.readOrCreate(server.getWorldPath(LevelResource.ROOT).resolve(WORLD_ID_FILE));
            if (SMOKE) {
                smoke(server);
                return;
            }
            if (!settings.hasKey()) {
                LOGGER.warn("Hopper has no server key yet, so it isn't sending stats. Add your key to"
                        + " config/{}/hopper.properties, then restart the server.", MOD_ID);
                return;
            }
            String version = version(MOD_ID);
            String minecraft = version("minecraft");
            CollectorInfo collector = new CollectorInfo(
                    Ids.readOrCreate(config.resolve("instance")), COLLECTOR, version, minecraft, server.usesAuthentication());
            String userAgent = COLLECTOR + "/" + version + " (Minecraft " + minecraft + ")";
            HttpTransport transport =
                    new HttpTransport(settings.endpoint(), settings.key(), userAgent, Duration.ofSeconds(30));
            Engine engine = new Engine(
                    collector, world, transport, new StateFile(config.resolve("state.json")), LOG, () -> readOnline(server));
            hopper = new Hopper(engine, LOG);
            hopper.start();
            hiding = new Hiding(settings.endpoint(), settings.key(), userAgent, Duration.ofSeconds(15), LOG);
            linking = new Linking(settings.endpoint(), settings.key(), userAgent, Duration.ofSeconds(15), LOG);
            LOGGER.info("Hopper is sending this server's stats to Flytower Stats");
        } catch (Exception e) {
            LOGGER.error("Hopper couldn't start, so it isn't sending stats", e);
            if (SMOKE) server.halt(false);
        }
    }

    /** For /stats hide and show, or null when this server isn't sending stats. */
    static Hiding hiding() {
        return hiding;
    }

    /** For /stats link, or null when this server isn't sending stats. */
    static Linking linking() {
        return linking;
    }

    public static void joined(ServerPlayer player) {
        Hopper h = hopper;
        if (h != null) h.joined(player.getUUID().toString(), Instant.now());
    }

    public static void left(ServerPlayer player) {
        Hopper h = hopper;
        if (h == null) return;
        try {
            h.left(StatsReader.read(player), Instant.now());
        } catch (RuntimeException e) {
            LOGGER.error("Hopper couldn't read {}'s stats as they left", player.getName().getString(), e);
        }
    }

    public static void stopping(MinecraftServer server) {
        if (SMOKE) LOGGER.info("Hopper smoke test: stopped");
        Hopper h = hopper;
        hopper = null;
        hiding = null;
        linking = null;
        if (h == null) return;
        try {
            h.stop(online(server), Instant.now());
        } catch (RuntimeException e) {
            LOGGER.error("Hopper couldn't save everything as the server stopped", e);
        }
    }

    private static List<PlayerValues> online(MinecraftServer server) {
        return server.getPlayerList().getPlayers().stream().map(StatsReader::read).toList();
    }

    /** From Hopper's thread: the counters are read on the server thread, between ticks. */
    private static List<PlayerValues> readOnline(MinecraftServer server) {
        try {
            return server.submit(() -> online(server)).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Couldn't read players' stats from the server", e);
        }
    }

    private static String version(String mod) {
        return FabricLoader.getInstance()
                .getModContainer(mod)
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    /**
     * CI only (-Dhopper.smoke=true): checks every mixin applied to this game version, then stops
     * the server. A hook that no longer fits makes the server fail to start instead.
     */
    private static void smoke(MinecraftServer server) throws ClassNotFoundException {
        Class<?> counter = Class.forName("net.minecraft.stats.ServerStatsCounter");
        if (!StatsCounterAccessor.class.isAssignableFrom(counter)) {
            throw new IllegalStateException("The stats counter accessor didn't apply");
        }
        online(server);
        // From the console they only answer that they're for players, which CI looks for in the log.
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "stats hide");
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "stats link");
        LOGGER.info("Hopper smoke test passed on Minecraft {}", version("minecraft"));
        server.halt(false);
    }
}
