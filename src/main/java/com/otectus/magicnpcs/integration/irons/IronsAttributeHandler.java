package com.otectus.magicnpcs.integration.irons;

import io.redspace.ironsspellbooks.api.registry.AttributeRegistry;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent;

/**
 * Ensures every living entity type carries Iron's mana attributes, so any type a
 * datapack loadout targets is guaranteed to have a {@code MAX_MANA}/{@code MANA_REGEN}
 * {@code AttributeInstance}.
 */
public final class IronsAttributeHandler {
    private IronsAttributeHandler() {}

    public static void onAttributeModify(EntityAttributeModificationEvent event) {
        for (EntityType<? extends LivingEntity> type : event.getTypes()) {
            if (!event.has(type, AttributeRegistry.MAX_MANA)) {
                event.add(type, AttributeRegistry.MAX_MANA);
            }
            if (!event.has(type, AttributeRegistry.MANA_REGEN)) {
                event.add(type, AttributeRegistry.MANA_REGEN);
            }
        }
    }
}
