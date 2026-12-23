package dev.flytower.hopper.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.flytower.hopper.Hiding;
import dev.flytower.hopper.Linking;
import dev.flytower.hopper.Setup;
import dev.flytower.hopper.fabric.mixin.CommandSourceStackAccessor;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.rcon.RconConsoleSource;

/**
 * {@code /stats hide}, {@code /stats show} and {@code /stats link}. Anyone may use them, for
 * themselves only: Stats takes this server's word for who asked, so there is no way to name
 * another player. {@code /stats setup} is for whoever runs the server: the console, and operators
 * who may also stop it.
 */
public final class StatsCommand {
    private static final String LINK_PAGE = "stats.flytower.dev/link";
    private static final String MANAGE_PAGE = "stats.flytower.dev/manage";

    private StatsCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("stats")
                .then(Commands.literal("hide").executes(c -> hide(c.getSource(), true)))
                .then(Commands.literal("show").executes(c -> hide(c.getSource(), false)))
                .then(Commands.literal("link")
                        .executes(c -> link(c.getSource(), Linking::newCode))
                        .then(Commands.literal("confirm").executes(c -> link(c.getSource(), Linking::confirm)))
                        // Greedy, as people type codes with spaces too.
                        .then(Commands.argument("code", text())
                                .executes(c -> {
                                    String code = StringArgumentType.getString(c, "code");
                                    return link(c.getSource(), (l, uuid, name) -> l.check(uuid, name, code));
                                })))
                .then(Commands.literal("setup")
                        // As Commands.LEVEL_OWNERS, which 26.4 moved to another class. 26.4 also refuses to
                        // start with a check that isn't one of its own.
                        .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_OWNER)))
                        .executes(c -> {
                            c.getSource().sendFailure(Component.literal("Get a code from your server's page at "
                                    + MANAGE_PAGE + ", then type /stats setup and the code."));
                            return 0;
                        })
                        .then(Commands.argument("code", text())
                                .executes(c -> setup(c.getSource(), StringArgumentType.getString(c, "code"))))));
    }

    private static int setup(CommandSourceStack source, String code) {
        Setup setup = HopperFabric.setup();
        if (setup == null) {
            source.sendFailure(Component.literal("Hopper couldn't start. The server log says why."));
            return 0;
        }
        MinecraftServer server = source.getServer();
        CommandSource typedBy = ((CommandSourceStackAccessor) source).hopper$source();
        setup.use(code)
                .thenAcceptAsync(
                        answer -> {
                            Component message = connect(server, answer);
                            // RCON has stopped listening by now, so its answer goes in the log.
                            (typedBy instanceof RconConsoleSource ? server : typedBy).sendSystemMessage(message);
                        },
                        server);
        return 1;
    }

    /** Starts sending if there is a new key, on the server thread. Says how it went. */
    private static Component connect(MinecraftServer server, Setup.Answer answer) {
        return switch (answer) {
            case Setup.Answer.Refused r -> failure(r.message());
            case Setup.Answer.Connected c -> {
                try {
                    HopperFabric.connect(server, c.settings());
                } catch (IOException | RuntimeException e) {
                    HopperFabric.LOGGER.error("Hopper has its key but couldn't start sending", e);
                    yield failure("Hopper has its key but couldn't start sending. The server log says why.");
                }
                String name = c.server() == null ? "your server" : "\"" + c.server() + "\"";
                yield c.saved()
                        ? Component.literal("Connected. This server's stats now go to " + name + " on Flytower Stats.")
                        : failure("Connected to " + name + " on Flytower Stats, but only until the server restarts,"
                                + " as Hopper couldn't save its key. The server log says why.");
            }
        };
    }

    /**
     * The rest of the line, as text. 26.4 refuses to start with Brigadier's own argument types in
     * its commands and has a StringArgument instead, which older versions don't have.
     */
    @SuppressWarnings("unchecked")
    private static ArgumentType<String> text() {
        Class<?> type;
        try {
            type = Class.forName("net.minecraft.commands.arguments.StringArgument");
        } catch (ClassNotFoundException e) {
            return StringArgumentType.greedyString();
        }
        try {
            return (ArgumentType<String>) type.getMethod("greedyString").invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Hopper doesn't know this Minecraft version's text arguments", e);
        }
    }

    private interface LinkCall {
        CompletableFuture<Linking.Answer> ask(Linking linking, String uuid, String name);
    }

    private static int hide(CommandSourceStack source, boolean hidden) {
        return run(
                source,
                HopperFabric.hiding(),
                (hiding, player) -> hiding.set(player.getUUID().toString(), hidden),
                answer -> answer.worked() ? Component.literal(answer.message()) : failure(answer.message()));
    }

    private static int link(CommandSourceStack source, LinkCall call) {
        return run(
                source,
                HopperFabric.linking(),
                (linking, player) ->
                        call.ask(linking, player.getUUID().toString(), player.getGameProfile().name()),
                StatsCommand::describe);
    }

    private interface Call<S, A> {
        CompletableFuture<A> ask(S service, ServerPlayer player);
    }

    /** Asks Stats for the player who typed the command, then tells only them the answer. */
    private static <S, A> int run(
            CommandSourceStack source, S service, Call<S, A> call, Function<A, Component> describe) {
        // It has to be the player who typed it, not one that someone else's /execute as picked.
        ServerPlayer player = source.getPlayer();
        if (player == null || ((CommandSourceStackAccessor) source).hopper$source() != player.commandSource()) {
            source.sendFailure(Component.literal("Only a player can use this, for themselves."));
            return 0;
        }
        if (service == null) {
            source.sendFailure(Component.literal("This server isn't sending stats to Flytower Stats."));
            return 0;
        }
        // Straight to the player: a command's own feedback is dropped when the server turns that off,
        // and they asked for this. Back on the server thread first.
        call.ask(service, player)
                .thenAcceptAsync(answer -> player.sendSystemMessage(describe.apply(answer)), source.getServer());
        return 1;
    }

    private static Component describe(Linking.Answer answer) {
        return switch (answer) {
            case Linking.Answer.Code c -> Component.literal("To link your player on this server, your code is ")
                    .append(button(c.code(), new ClickEvent.CopyToClipboard(c.code()), "Click to copy"))
                    .append(". Type it at ")
                    .append(linkPage())
                    .append(" within " + c.minutes() + (c.minutes() == 1 ? " minute" : " minutes")
                            + ". Don't share it, as anyone who has it can link your player to their account.");
            case Linking.Answer.Confirm c -> Component.literal("That code is for ")
                    .append(account(c.account()))
                    .append(". Is that yours, and do you want to link to it on this server? ")
                    .append(button(
                            "Yes, link me", new ClickEvent.RunCommand("/stats link confirm"), "/stats link confirm"))
                    .append(" or type /stats link confirm. If it isn't yours, do nothing.");
            case Linking.Answer.Linked l -> Component.literal("You're linked to ")
                    .append(account(l.account()))
                    .append(" on this server. You can unlink at ")
                    .append(linkPage())
                    .append(".");
            case Linking.Answer.Refused r -> failure(r.message());
        };
    }

    private static Component account(String name) {
        return name == null
                ? Component.literal("a Flytower account with no name")
                : Component.literal("the Flytower account ")
                        .append(Component.literal("\"" + name + "\"").withStyle(ChatFormatting.YELLOW));
    }

    private static MutableComponent linkPage() {
        return Component.literal(LINK_PAGE)
                .withStyle(s -> s.withUnderlined(true)
                        .withClickEvent(new ClickEvent.OpenUrl(URI.create("https://" + LINK_PAGE))));
    }

    private static MutableComponent button(String text, ClickEvent click, String hover) {
        return Component.literal("[" + text + "]")
                .withStyle(s -> s.withColor(ChatFormatting.GREEN)
                        .withClickEvent(click)
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
    }

    private static Component failure(String message) {
        return Component.literal(message).withStyle(ChatFormatting.RED);
    }
}
