package com.otectus.magicnpcs.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.training.LessonDefinition;
import com.otectus.magicnpcs.core.training.ResidentRole;
import net.minecraft.data.CachedOutput;
import net.minecraft.data.DataProvider;
import net.minecraft.data.PackOutput;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Generates the eight shipped {@code data/magicnpcs/field_lessons/*.json} and six curated
 * {@code data/magicnpcs/resident_roles/*.json} definitions (§10 R15, §11 R09).
 */
public final class TrainingProvider implements DataProvider {

    private final PackOutput.PathProvider lessonsPath;
    private final PackOutput.PathProvider rolesPath;

    public TrainingProvider(PackOutput output) {
        this.lessonsPath = output.createPathProvider(PackOutput.Target.DATA_PACK, "field_lessons");
        this.rolesPath = output.createPathProvider(PackOutput.Target.DATA_PACK, "resident_roles");
    }

    @Override
    public CompletableFuture<?> run(CachedOutput cache) {
        List<CompletableFuture<?>> futures = new ArrayList<>();

        for (LessonDefinition def : LessonDefinition.builtInDefaults().values()) {
            JsonObject json = serializeLesson(def);
            futures.add(DataProvider.saveStable(cache, json, lessonsPath.json(def.id())));
        }

        for (ResidentRole role : ResidentRole.builtInDefaults().values()) {
            JsonObject json = serializeRole(role);
            futures.add(DataProvider.saveStable(cache, json, rolesPath.json(role.id())));
        }

        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    public static JsonObject serializeLesson(LessonDefinition def) {
        JsonObject o = new JsonObject();
        o.addProperty("format", 1);
        o.addProperty("enabled", def.enabled());
        o.addProperty("action", def.action().actionId());
        if (def.isMagical() && def.spell() != null) {
            o.addProperty("spell", def.spell().toString());
        }
        o.addProperty("title", def.titleKey());
        o.addProperty("description", def.descriptionKey());
        o.addProperty("icon", def.icon().toString());
        if (def.action().supportsRange()) {
            if (def.minRange() > 0.0D) {
                o.addProperty("min_range", cleanNumber(def.minRange()));
            }
            o.addProperty("range", cleanNumber(def.range()));
        }
        if (def.action().supportsThreshold() && def.threshold() != null) {
            o.addProperty("threshold", def.threshold());
        }
        if (def.action().supportsAmount() && def.amount() != null) {
            o.addProperty("amount", def.amount());
        }
        if (def.action().supportsShotTuning()) {
            if (def.safetyRadius() != null) {
                o.addProperty("safety_radius", def.safetyRadius());
            }
            if (def.windup() != null) {
                o.addProperty("windup", def.windup());
            }
        }
        o.addProperty("cooldown", def.cooldown());
        o.addProperty("starting", def.starting());
        return o;
    }

    public static JsonObject serializeRole(ResidentRole role) {
        JsonObject o = new JsonObject();
        o.addProperty("format", 1);
        o.addProperty("enabled", role.enabled());

        JsonArray profs = new JsonArray();
        for (ResourceLocation p : role.professions()) {
            profs.add(p.toString());
        }
        o.add("professions", profs);
        o.addProperty("role", role.roleKind().jsonValue());
        o.addProperty("priority", role.priority());
        o.addProperty("chance", role.chance());
        o.addProperty("max_mana", cleanNumber(role.maxMana()));
        o.addProperty("mana_regen", cleanNumber(role.manaRegen()));

        JsonArray subjects = new JsonArray();
        for (ResourceLocation s : role.subjects()) {
            subjects.add(s.toString());
        }
        o.add("subjects", subjects);

        JsonArray spells = new JsonArray();
        for (LoadoutEntry e : role.spells()) {
            spells.add(serializeRoleSpell(e));
        }
        o.add("spells", spells);
        return o;
    }

    private static JsonObject serializeRoleSpell(LoadoutEntry e) {
        JsonObject s = new JsonObject();
        s.addProperty("spell", e.spell().toString());
        s.addProperty("role", e.role().name().toLowerCase(java.util.Locale.ROOT));
        if (e.recipient() != null) {
            s.addProperty("recipient", e.recipient().jsonValue());
        }
        if (e.recipientHealthAtMost() != null) {
            s.addProperty("recipient_health_at_most", e.recipientHealthAtMost());
        }
        if (e.allyRadius() != null) {
            s.addProperty("ally_radius", cleanNumber(e.allyRadius()));
        }
        if (e.residentTrigger() != null && e.residentTrigger() != LoadoutEntry.ResidentTrigger.ORDINARY) {
            s.addProperty("trigger", e.residentTrigger().jsonValue());
        }
        if (e.selfThreshold() != null) {
            s.addProperty("self_threshold", e.selfThreshold());
        }
        s.addProperty("level", e.level());
        s.addProperty("weight", e.weight());
        if (e.minRange() > 0.0D) {
            s.addProperty("min_range", cleanNumber(e.minRange()));
        }
        if (e.maxRange() > 0.0D) {
            s.addProperty("max_range", cleanNumber(e.maxRange()));
        }
        if (e.safetyRadius() > 0.0D) {
            s.addProperty("safety_radius", e.safetyRadius());
        }
        if (e.windupTicks() != null) {
            s.addProperty("windup", e.windupTicks());
        }
        if (e.cooldownTicks() != null) {
            s.addProperty("cooldown", e.cooldownTicks());
        }
        return s;
    }

    private static Number cleanNumber(double d) {
        return d == Math.rint(d) ? (long) d : d;
    }

    @Override
    public String getName() {
        return "Magic NPCs field lessons and resident roles";
    }
}
