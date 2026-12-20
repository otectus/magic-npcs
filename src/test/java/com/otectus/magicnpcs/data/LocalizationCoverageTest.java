package com.otectus.magicnpcs.data;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.otectus.magicnpcs.config.MagicNpcsConfig;
import com.otectus.magicnpcs.core.training.LessonAction;
import com.otectus.magicnpcs.core.training.LessonDefinition;
import com.otectus.magicnpcs.core.training.ResidentRole;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 100% localization coverage for every config translation key across SERVER, COMMON, and
 * CLIENT specs (resolves A15), every shipped lesson, role, advancement, item, and verifies all 17
 * shipped textures exist on disk (§10 R15).
 */
class LocalizationCoverageTest {

    private static final Path RESOURCES = Path.of("src/main/resources/assets/magicnpcs");

    @Test
    void everyConfigSpecKeyHasEnglishTranslation() throws Exception {
        JsonObject lang = loadLang();
        Set<String> expected = new LinkedHashSet<>();
        collectSpecTranslationKeys(MagicNpcsConfig.SPEC.getSpec(), expected);
        collectSpecTranslationKeys(MagicNpcsConfig.COMMON_SPEC.getSpec(), expected);
        collectSpecTranslationKeys(MagicNpcsConfig.CLIENT_SPEC.getSpec(), expected);

        assertFalse(expected.isEmpty(), "Expected non-empty config translation key inventory");
        List<String> missing = new ArrayList<>();
        for (String key : expected) {
            if (!lang.has(key) || lang.get(key).getAsString().isBlank()) {
                missing.add(key);
            }
        }
        assertTrue(missing.isEmpty(), "Missing en_us.json config keys (" + missing.size() + "): " + missing);
    }

    @Test
    void allShippedLessonsRolesAdvancementsAndTexturesExist() throws Exception {
        JsonObject lang = loadLang();

        // 8 lessons + icons
        for (LessonDefinition def : LessonDefinition.builtInDefaults().values()) {
            assertTrue(lang.has(def.titleKey()), "Missing lesson title key: " + def.titleKey());
            assertTrue(lang.has(def.descriptionKey()), "Missing lesson description key: " + def.descriptionKey());
            Path iconFile = RESOURCES.resolve(def.icon().getPath());
            assertTrue(Files.isRegularFile(iconFile), "Missing lesson icon PNG: " + iconFile);
        }

        // 6 roles
        for (ResidentRole role : ResidentRole.builtInDefaults().values()) {
            String key = "role.magicnpcs." + role.id().getPath();
            assertTrue(lang.has(key), "Missing role key: " + key);
        }

        // 6 advancements
        for (String node : new String[]{"root", "supply", "learn", "teach", "rescue", "defend"}) {
            assertTrue(lang.has("advancement.magicnpcs.field." + node + ".title"), "Missing adv title: " + node);
            assertTrue(lang.has("advancement.magicnpcs.field." + node + ".desc"), "Missing adv desc: " + node);
        }

        // Required UI & item textures (§10 R15)
        for (String rel : new String[]{
                "textures/item/school_tome.png",
                "textures/item/field_wrap.png",
                "textures/gui/tome/panel.png",
                "textures/gui/tome/teach.png",
                "textures/gui/tome/learned.png",
                "textures/gui/tome/locked.png",
                "textures/gui/tome/paused.png",
                "textures/gui/tome/supply.png",
                "textures/gui/tome/clock.png",
                "models/item/school_tome.json",
                "models/item/field_wrap.json"
        }) {
            assertTrue(Files.isRegularFile(RESOURCES.resolve(rel)), "Missing required asset: " + rel);
        }
    }

    private static JsonObject loadLang() throws Exception {
        Path langFile = RESOURCES.resolve("lang/en_us.json");
        assertTrue(Files.isRegularFile(langFile));
        JsonElement el = JsonParser.parseString(Files.readString(langFile));
        return el.getAsJsonObject();
    }

    private static void collectSpecTranslationKeys(UnmodifiableConfig spec, Set<String> out) {
        for (Map.Entry<String, Object> entry : spec.valueMap().entrySet()) {
            Object val = entry.getValue();
            if (val instanceof ForgeConfigSpec.ValueSpec vs) {
                String key = vs.getTranslationKey();
                if (key != null && !key.isBlank()) {
                    out.add(key);
                }
            } else if (val instanceof UnmodifiableConfig nested) {
                collectSpecTranslationKeys(nested, out);
            }
        }
    }
}
