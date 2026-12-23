package dev.flytower.hopper.fabric;

import com.mojang.brigadier.CommandDispatcher;
import dev.flytower.hopper.Hiding;
import dev.flytower.hopper.fabric.mixin.CommandSourceStackAccessor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /stats hide} and {@code /stats show}. Anyone may use them, for themselves only: Stats
 * takes this server's word for who asked, so there is no way to name another player.
 */
public final class StatsCommand {
    private StatsCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("stats")
                .then(Commands.literal("hide").executes(c -> set(c.getSource(), true)))
                .then(Commands.literal("show").executes(c -> set(c.getSource(), false))));
    }

    private static int set(CommandSourceStack source, boolean hidden) {
        // It has to be the player who typed it, not one that someone else's /execute as picked.
        ServerPlayer player = source.getPlayer();
        if (player == null || ((CommandSourceStackAccessor) source).hopper$source() != player.commandSource()) {
            source.sendFailure(Component.literal("Only a player can use this, for themselves."));
            return 0;
        }
        Hiding hiding = HopperFabric.hiding();
        if (hiding == null) {
            source.sendFailure(Component.literal("This server isn't sending stats to Flytower Stats."));
            return 0;
        }
        MinecraftServer server = source.getServer();
        hiding.set(player.getUUID().toString(), hidden).thenAcceptAsync(answer -> tell(source, answer), server);
        return 1;
    }

    /** Back on the server thread. Only the player sees it. */
    private static void tell(CommandSourceStack source, Hiding.Answer answer) {
        Component message = Component.literal(answer.message());
        if (answer.worked()) source.sendSuccess(() -> message, false);
        else source.sendFailure(message);
    }
}
