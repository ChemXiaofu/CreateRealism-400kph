package net.Realism.mixin;

import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import com.simibubi.create.content.trains.entity.Train;
import net.Realism.Interfaces.ITrainInterface;
import net.Realism.trains.etcs.ETCS;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Routes Create's manual control speed target through ETCS AFB before it is applied, so
 * holding W cannot override AFB braking: Create's control handler runs in the level tick
 * (before the train tick in which ETCS applies its braking), so without this clamp its
 * acceleration step and AFB's deceleration step would cancel each other out.
 */
@Mixin(value = CarriageContraptionEntity.class, remap = false)
public class TrainControlsMixin {

    @Redirect(method = "control",
            at = @At(value = "INVOKE",
                    target = "Lcom/simibubi/create/content/trains/entity/Train;approachTargetSpeed(F)V"))
    private void realism$afbClampManualTarget(Train train, float accelerationMod) {
        if (train instanceof ITrainInterface rtrain) {
            ETCS etcs = rtrain.realism$getETCS();
            if (etcs != null) etcs.clampAfbManualTarget(train);
        }
        train.approachTargetSpeed(accelerationMod);
    }
}
