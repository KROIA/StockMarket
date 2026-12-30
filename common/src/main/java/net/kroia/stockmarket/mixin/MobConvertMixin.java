package net.kroia.stockmarket.mixin;

import net.kroia.stockmarket.villagertrading.VillagerTradeRewriter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** SM-554: a zombified or cured villager keeps its offers under a new UUID; its saved original trades follow it. */
@Mixin(Mob.class)
public class MobConvertMixin {

    // No target arguments: convertTo has other parameters from 1.21.2 on.
    @Inject(method = "convertTo", at = @At("RETURN"))
    private void stockmarket$moveVillagerTrades(CallbackInfoReturnable<Mob> cir) {
        VillagerTradeRewriter.onConverted((Entity) (Object) this, cir.getReturnValue());
    }
}
