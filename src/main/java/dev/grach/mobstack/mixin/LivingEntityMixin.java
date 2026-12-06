package dev.grach.mobstack.mixin;

import dev.grach.mobstack.MobStack;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The server tells the client the damage type of every hit; cramming damage reveals the server's limit. */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
    @Inject(method = "handleDamageEvent", at = @At("HEAD"))
    private void mobstack$damage(DamageSource source, CallbackInfo ci) {
        MobStack.onDamage((LivingEntity) (Object) this, source);
    }
}
