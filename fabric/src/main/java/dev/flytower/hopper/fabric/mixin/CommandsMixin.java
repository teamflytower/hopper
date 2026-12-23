package dev.flytower.hopper.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyReceiver;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ResultConsumer;
import dev.flytower.hopper.fabric.StatsCommand;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Adds /stats beside the game's own commands, each time it builds them (at start and on /reload).
 * It hooks the last thing every 26.x does with the full list of commands: 26.4 no longer keeps the
 * list afterwards, so adding to it any later would do nothing.
 */
@Mixin(Commands.class)
abstract class CommandsMixin {
    @ModifyReceiver(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/brigadier/CommandDispatcher;setConsumer(Lcom/mojang/brigadier/ResultConsumer;)V"))
    private CommandDispatcher<CommandSourceStack> hopper$addCommands(
            CommandDispatcher<CommandSourceStack> dispatcher, ResultConsumer<CommandSourceStack> consumer) {
        StatsCommand.register(dispatcher);
        return dispatcher;
    }
}
