package com.otectus.magicnpcs.integration.irons;

import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.api.event.MagicNpcCastEvent;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.training.ObservationService;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;

/**
 * Wires every Iron's-touching handler. Referenced ONLY from inside the
 * {@code IronsCompat.isLoaded()} guard in {@link MagicNpcs}, so this class — and
 * the entire {@code integration.irons} package's Iron's imports — classload only
 * when Iron's Spellbooks is present.
 */
public final class IronsIntegration {
    private IronsIntegration() {}

    public static void init(IEventBus modEventBus) {
        // EntityAttributeModificationEvent is a MOD-bus event.
        modEventBus.addListener(IronsAttributeHandler::onAttributeModify);
        // Register the neutral Iron's runtime hook for Tome/training/commands.
        IronsSpellcasterHandler.registerHostHook();
        // Bridge genuine AI casts to ObservationService (Watch learning, demonstration, rescue/defend).
        CastCoordinator.registerObserver(new CastCoordinator.LifecycleObserver() {
            @Override
            public void onAccepted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                   LivingEntity recipient, MagicNpcCastEvent.CastSource source,
                                   long attemptSequence) {
                if (source == MagicNpcCastEvent.CastSource.AI) {
                    ObservationService.onAiCastAccepted(caster, canonicalSpell, intent, attemptSequence);
                }
            }

            @Override
            public void onCompleted(Mob caster, ResourceLocation canonicalSpell, CastIntent intent,
                                    LivingEntity recipient, MagicNpcCastEvent.CastSource source,
                                    long attemptSequence, String lessonActionKey, float recipientHealthBefore) {
                if (source == MagicNpcCastEvent.CastSource.AI) {
                    ObservationService.onAiCastCompleted(caster, canonicalSpell, intent, recipient,
                            attemptSequence, lessonActionKey, recipientHealthBefore);
                }
            }

            @Override
            public void onCancelled(Mob caster, ResourceLocation canonicalSpell, long attemptSequence) {
                ObservationService.onAiCastCancelled(caster, attemptSequence);
            }
        });
        // EntityJoinLevelEvent + LivingTickEvent are FORGE-bus events.
        MinecraftForge.EVENT_BUS.register(new IronsSpellcasterHandler());
        MagicNpcs.LOGGER.info("Iron's mob-casting integration wired.");
    }
}
