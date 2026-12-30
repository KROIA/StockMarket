package net.kroia.stockmarket.mixin;

import net.kroia.stockmarket.villagertrading.VillagerTradeRewriter;
import net.minecraft.world.entity.Entity;
//import net.minecraft.world.entity.npc.WanderingTrader; // mc<=1.21.10
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader; // mc>=1.21.11
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** SM-554: forgets the saved original trades of a wandering trader that despawned. */
@Mixin(WanderingTrader.class)
public class WanderingTraderMixin {

    @Inject(method = "maybeDespawn", at = @At("TAIL"))
    private void stockmarket$forgetTraderTrades(CallbackInfo ci) {
        Entity trader = (Entity) (Object) this;
        if (trader.isRemoved())
            VillagerTradeRewriter.onGone(trader);
    }
}
