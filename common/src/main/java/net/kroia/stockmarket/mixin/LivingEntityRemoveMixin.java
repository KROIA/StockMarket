package net.kroia.stockmarket.mixin;

import net.kroia.stockmarket.villagertrading.VillagerTradeRewriter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** SM-554: forgets the saved original trades of a villager that died. */
@Mixin(LivingEntity.class)
public class LivingEntityRemoveMixin {

    // Only KILLED: a chunk unload, a dimension change or a discard does not mean the villager is gone.
    @Inject(method = "remove", at = @At("HEAD"))
    private void stockmarket$forgetVillagerTrades(Entity.RemovalReason reason, CallbackInfo ci) {
        if (reason == Entity.RemovalReason.KILLED)
            VillagerTradeRewriter.onGone((Entity) (Object) this);
    }
}
