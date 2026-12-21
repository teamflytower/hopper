package dev.flytower.hopper.fabric.mixin;

import dev.flytower.hopper.fabric.HopperFabric;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Joins, and leaves with the player's last values, read as the game saves them. */
@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void hopper$joined(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        HopperFabric.joined(player);
    }

    // Just before the game saves them, so the game has already counted this leave (leave_game)
    // and Hopper sends the same values the stats file gets.
    @Inject(
            method = "remove",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/players/PlayerList;save(Lnet/minecraft/server/level/ServerPlayer;)V"))
    private void hopper$left(ServerPlayer player, CallbackInfo ci) {
        HopperFabric.left(player);
    }
}
