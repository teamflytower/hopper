package dev.flytower.hopper.fabric.mixin;

import dev.flytower.hopper.fabric.HopperFabric;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Starts Hopper once the world is loaded, and stops it before the players are let go. */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    @Inject(method = "loadLevel", at = @At("TAIL"))
    private void hopper$started(CallbackInfo ci) {
        HopperFabric.started((MinecraftServer) (Object) this);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void hopper$stopping(CallbackInfo ci) {
        HopperFabric.stopping((MinecraftServer) (Object) this);
    }
}
