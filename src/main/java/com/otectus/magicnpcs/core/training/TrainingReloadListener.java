package com.otectus.magicnpcs.core.training;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.otectus.magicnpcs.MagicNpcs;
import com.otectus.magicnpcs.core.caster.CastIntent;
import com.otectus.magicnpcs.core.caster.RecipientPolicy;
import com.otectus.magicnpcs.core.loadout.LoadoutEntry;
import com.otectus.magicnpcs.core.loadout.LoadoutProblem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Coordinated reload listener for {@code data/<ns>/field_lessons/*.json} and
 * {@code data/<ns>/resident_roles/*.json} (R09, §11).
 *
 * <p>Enforces exact §11 bounds and rules:
 * <ul>
 *   <li>Max 256 lessons, 128 resident roles, 32 KiB per file, strict UTF-8, duplicate-key rejection;</li>
 *   <li>Complete tombstones {@code {"format":1,"enabled":false}};</li>
 *   <li>Strict key allowlists (rejects unknown keys &amp; properties with no consumer);</li>
 *   <li>Atomic paired publish: on reload errors, retains the prior coherent pair of lessons and
 *       roles while suppressing any conflicted corrupt override IDs without re-enabling a
 *       shadowed lower layer.</li>
 * </ul>
 */
public final class TrainingReloadListener extends SimplePreparableReloadListener<TrainingReloadListener.Prepared> {

    public static final String LESSONS_DIR = "field_lessons";
    public static final String ROLES_DIR = "resident_roles";
    public static final int MAX_LESSONS = 256;
    public static final int MAX_ROLES = 128;
    public static final int MAX_FILE_BYTES = 32 * 1024;
    public static final int MAX_KEY_LENGTH = 128;
    public static final int MAX_ICON_LENGTH = 192;

    private static final Set<String> LESSON_KEYS = Set.of(
            "format", "enabled", "action", "spell", "title", "description", "icon",
            "min_range", "range", "threshold", "cooldown", "amount", "windup", "safety_radius", "starting");

    private static final Set<String> ROLE_KEYS = Set.of(
            "format", "enabled", "professions", "role", "priority", "chance",
            "max_mana", "mana_regen", "subjects", "spells");

    private static final Set<String> ROLE_SPELL_KEYS = Set.of(
            "spell", "role", "recipient", "recipient_health_at_most", "ally_radius",
            "level", "weight", "min_range", "max_range", "safety_radius",
            "windup", "cooldown", "cooldown_multiplier", "cast_time", "cast_time_multiplier",
            "cast_chance", "trigger", "self_threshold");

    public record RawEntry(ResourceLocation id, String packId, String text, String error) {}

    public record Prepared(List<RawEntry> rawLessons, List<RawEntry> rawRoles,
                           List<TrainingCatalog.CatalogProblem> ioProblems) {}

    @Override
    protected Prepared prepare(ResourceManager resourceManager, ProfilerFiller profiler) {
        List<TrainingCatalog.CatalogProblem> ioProblems = new ArrayList<>();
        List<RawEntry> rawLessons = readDirectory(resourceManager, LESSONS_DIR, MAX_LESSONS, ioProblems);
        List<RawEntry> rawRoles = readDirectory(resourceManager, ROLES_DIR, MAX_ROLES, ioProblems);
        return new Prepared(rawLessons, rawRoles, ioProblems);
    }

    private static List<RawEntry> readDirectory(ResourceManager rm, String dir, int limit,
                                                List<TrainingCatalog.CatalogProblem> problems) {
        Map<ResourceLocation, Resource> found = rm.listResources(dir, id -> id.getPath().endsWith(".json"));
        List<Map.Entry<ResourceLocation, Resource>> sorted = new ArrayList<>(found.entrySet());
        sorted.sort(Map.Entry.comparingByKey());

        List<RawEntry> out = new ArrayList<>();
        int count = 0;
        for (Map.Entry<ResourceLocation, Resource> entry : sorted) {
            ResourceLocation fileLoc = entry.getKey();
            String path = fileLoc.getPath();
            String stem = path.substring(dir.length() + 1, path.length() - ".json".length());
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(fileLoc.getNamespace(), stem);
            String packId = entry.getValue().sourcePackId();
            if (++count > limit) {
                problems.add(new TrainingCatalog.CatalogProblem(dir, id, packId,
                        LoadoutProblem.error("CATALOG_LIMIT_EXCEEDED", "/",
                                "exceeded maximum of " + limit + " entries in " + dir)));
                continue;
            }
            try (InputStream in = entry.getValue().open()) {
                byte[] bytes = readBounded(in, MAX_FILE_BYTES + 1);
                if (bytes.length > MAX_FILE_BYTES) {
                    problems.add(new TrainingCatalog.CatalogProblem(dir, id, packId,
                            LoadoutProblem.error("FILE_TOO_LARGE", "/",
                                    "file exceeds 32 KiB limit (" + bytes.length + " bytes)")));
                    out.add(new RawEntry(id, packId, null, "file exceeds 32 KiB"));
                    continue;
                }
                String text = decodeStrictUtf8(bytes);
                out.add(new RawEntry(id, packId, text, null));
            } catch (CharacterCodingException ex) {
                problems.add(new TrainingCatalog.CatalogProblem(dir, id, packId,
                        LoadoutProblem.error("INVALID_UTF8", "/", "file is not valid UTF-8")));
                out.add(new RawEntry(id, packId, null, "invalid UTF-8"));
            } catch (IOException ex) {
                problems.add(new TrainingCatalog.CatalogProblem(dir, id, packId,
                        LoadoutProblem.error("IO_ERROR", "/", ex.getMessage())));
                out.add(new RawEntry(id, packId, null, ex.getMessage()));
            }
        }
        return out;
    }

    @Override
    protected void apply(Prepared prepared, ResourceManager resourceManager, ProfilerFiller profiler) {
        TrainingCatalog prior = TrainingCatalog.current();
        TrainingCatalog parsed = parseAndBuild(prepared, prior);
        TrainingCatalog.publish(parsed);
    }

    /**
     * Pure parsing & paired catalog construction (callable directly by unit tests without a
     * ResourceManager!).
     */
    public static TrainingCatalog parseAndBuild(Prepared prepared, TrainingCatalog prior) {
        List<TrainingCatalog.CatalogProblem> problems = new ArrayList<>(prepared.ioProblems());
        Map<ResourceLocation, LessonDefinition> lessons = new LinkedHashMap<>();
        Set<ResourceLocation> corruptLessonIds = new LinkedHashSet<>();

        // If no data files were discovered at all (e.g. unit test / bare world), seed defaults.
        if (prepared.rawLessons().isEmpty() && prepared.rawRoles().isEmpty() && problems.isEmpty()) {
            return TrainingCatalog.createDefaults();
        }

        // 1. Parse all field_lessons files.
        for (RawEntry raw : prepared.rawLessons()) {
            if (raw.error() != null || raw.text() == null) {
                corruptLessonIds.add(raw.id());
                continue;
            }
            try {
                JsonObject obj = parseStrictObject(raw.text());
                LessonDefinition def = parseLesson(raw.id(), obj, problems, raw.packId());
                if (def != null) {
                    lessons.put(raw.id(), def);
                } else {
                    corruptLessonIds.add(raw.id());
                }
            } catch (RuntimeException ex) {
                corruptLessonIds.add(raw.id());
                problems.add(new TrainingCatalog.CatalogProblem(LESSONS_DIR, raw.id(), raw.packId(),
                        LoadoutProblem.error("JSON_PARSE_ERROR", "/", ex.getMessage())));
            }
        }

        // 2. Parse all resident_roles files.
        Map<ResourceLocation, ResidentRole> roles = new LinkedHashMap<>();
        Set<ResourceLocation> corruptRoleIds = new LinkedHashSet<>();
        for (RawEntry raw : prepared.rawRoles()) {
            if (raw.error() != null || raw.text() == null) {
                corruptRoleIds.add(raw.id());
                continue;
            }
            try {
                JsonObject obj = parseStrictObject(raw.text());
                ResidentRole role = parseRole(raw.id(), obj, lessons, problems, raw.packId());
                if (role != null) {
                    roles.put(raw.id(), role);
                } else {
                    corruptRoleIds.add(raw.id());
                }
            } catch (RuntimeException ex) {
                corruptRoleIds.add(raw.id());
                problems.add(new TrainingCatalog.CatalogProblem(ROLES_DIR, raw.id(), raw.packId(),
                        LoadoutProblem.error("JSON_PARSE_ERROR", "/", ex.getMessage())));
            }
        }

        boolean hasErrors = problems.stream().anyMatch(p -> p.problem().severity() == LoadoutProblem.Severity.ERROR);
        for (TrainingCatalog.CatalogProblem p : problems) {
            if (p.problem().severity() == LoadoutProblem.Severity.ERROR) {
                MagicNpcs.LOGGER.error("[magicnpcs] {}", p.describe());
            } else {
                MagicNpcs.LOGGER.warn("[magicnpcs] {}", p.describe());
            }
        }

        // §11 Loading rules: on reload errors, retain prior coherent pair while suppressing
        // conflicted corrupt override IDs without re-enabling a shadowed lower layer!
        if (hasErrors && prior != null && (!prior.allLessons().isEmpty() || !prior.allRoles().isEmpty())) {
            Map<ResourceLocation, LessonDefinition> keptLessons = new LinkedHashMap<>(prior.allLessons());
            for (ResourceLocation bad : corruptLessonIds) {
                keptLessons.remove(bad);
            }
            Map<ResourceLocation, ResidentRole> keptRoles = new LinkedHashMap<>(prior.allRoles());
            for (ResourceLocation bad : corruptRoleIds) {
                keptRoles.remove(bad);
            }
            MagicNpcs.LOGGER.warn("[magicnpcs] Retaining prior coherent field_lessons/resident_roles catalog "
                    + "after {} error(s); suppressed {} corrupt lesson(s) and {} corrupt role(s).",
                    problems.stream().filter(p -> p.problem().severity() == LoadoutProblem.Severity.ERROR).count(),
                    corruptLessonIds.size(), corruptRoleIds.size());
            return new TrainingCatalog(TrainingCatalog.nextEpoch(), keptLessons, keptRoles,
                    problems, corruptLessonIds, corruptRoleIds);
        }

        return new TrainingCatalog(TrainingCatalog.nextEpoch(), lessons, roles,
                problems, corruptLessonIds, corruptRoleIds);
    }

    // --- Lesson parser (§11 R09) -----------------------------------------------------------------

    private static LessonDefinition parseLesson(ResourceLocation id, JsonObject obj,
                                                List<TrainingCatalog.CatalogProblem> problems, String packId) {
        for (String key : obj.keySet()) {
            if (!LESSON_KEYS.contains(key)) {
                problems.add(err(LESSONS_DIR, id, packId, "UNKNOWN_FIELD", "/" + key,
                        "unknown field '" + key + "' in field_lessons entry"));
                return null;
            }
        }
        Integer format = optInt(obj, "format");
        if (format == null || format != 1) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_FORMAT", "/format", "required format=1"));
            return null;
        }
        boolean enabled = optBool(obj, "enabled", true);
        // Complete tombstone: {"format":1,"enabled":false}
        if (!enabled && obj.size() <= 2 && (!obj.has("action"))) {
            return LessonDefinition.tombstone(id);
        }
        String actionRaw = optString(obj, "action");
        LessonAction action = LessonAction.parse(actionRaw);
        if (action == null) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_ACTION", "/action",
                    "unknown lesson action '" + actionRaw + "'"));
            return null;
        }
        if (!enabled) {
            return LessonDefinition.tombstone(id);
        }

        String titleKey = optString(obj, "title");
        String descKey = optString(obj, "description");
        String iconStr = optString(obj, "icon");
        if (titleKey == null || titleKey.isBlank() || titleKey.length() > MAX_KEY_LENGTH) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_TITLE", "/title",
                    "title must be a non-empty translation key <= 128 chars"));
            return null;
        }
        if (descKey == null || descKey.isBlank() || descKey.length() > MAX_KEY_LENGTH) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_DESCRIPTION", "/description",
                    "description must be a non-empty translation key <= 128 chars"));
            return null;
        }
        ResourceLocation icon = (iconStr == null || iconStr.length() > MAX_ICON_LENGTH || !iconStr.endsWith(".png"))
                ? null : ResourceLocation.tryParse(iconStr);
        if (icon == null) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_ICON", "/icon",
                    "icon must be a valid namespaced .png ResourceLocation <= 192 chars"));
            return null;
        }

        // Spell binding check (§11: canonical spell required for magic, forbidden for practical).
        ResourceLocation spell = null;
        if (obj.has("spell")) {
            if (!action.isMagical()) {
                problems.add(err(LESSONS_DIR, id, packId, "UNUSED_PROPERTY", "/spell",
                        "practical lesson '" + action.actionId() + "' does not accept 'spell'"));
                return null;
            }
            String sRaw = optString(obj, "spell");
            spell = sRaw == null ? null : ResourceLocation.tryParse(sRaw);
            if (spell == null || !action.acceptsSpell(spell)) {
                problems.add(err(LESSONS_DIR, id, packId, "UNSUPPORTED_SPELL_BINDING", "/spell",
                        "spell '" + sRaw + "' is not in the reviewed allowlist for action " + action.actionId()));
                return null;
            }
        } else if (action.isMagical()) {
            problems.add(err(LESSONS_DIR, id, packId, "MISSING_SPELL", "/spell",
                    "magical lesson '" + action.actionId() + "' requires canonical 'spell'"));
            return null;
        }

        // Reject properties with no consumer (§11).
        if (!action.supportsRange() && (obj.has("min_range") || obj.has("range"))) {
            problems.add(err(LESSONS_DIR, id, packId, "UNUSED_PROPERTY", "/range",
                    "self-cast lesson '" + action.actionId() + "' must not specify range/min_range"));
            return null;
        }
        if (!action.supportsThreshold() && obj.has("threshold")) {
            problems.add(err(LESSONS_DIR, id, packId, "UNUSED_PROPERTY", "/threshold",
                    "lesson '" + action.actionId() + "' has no HP threshold consumer"));
            return null;
        }
        if (!action.supportsAmount() && obj.has("amount")) {
            problems.add(err(LESSONS_DIR, id, packId, "UNUSED_PROPERTY", "/amount",
                    "lesson '" + action.actionId() + "' has no healing amount consumer"));
            return null;
        }
        if (!action.supportsShotTuning() && (obj.has("windup") || obj.has("safety_radius"))) {
            problems.add(err(LESSONS_DIR, id, packId, "UNUSED_PROPERTY", "/windup",
                    "non-shot lesson '" + action.actionId() + "' must not specify windup/safety_radius"));
            return null;
        }

        boolean starting = optBool(obj, "starting", false);
        if (starting && action.isMagical()) {
            problems.add(err(LESSONS_DIR, id, packId, "INVALID_STARTING", "/starting",
                    "only practical lessons may set starting=true"));
            return null;
        }

        double range = action.defaultRange();
        double minRange = action.defaultMinRange();
        if (action.supportsRange()) {
            if (obj.has("range")) {
                Double r = optFiniteDouble(obj, "range");
                if (r == null || r < 1.0D || r > 24.0D) {
                    problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/range",
                            "range must be finite in [1, 24]"));
                    return null;
                }
                range = r;
            }
            if (obj.has("min_range")) {
                Double mr = optFiniteDouble(obj, "min_range");
                if (mr == null || mr < 0.0D || mr > range) {
                    problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/min_range",
                            "min_range must be finite in [0, range]"));
                    return null;
                }
                minRange = mr;
            }
            if (minRange > range) {
                problems.add(err(LESSONS_DIR, id, packId, "CONTRADICTORY_RANGE", "/min_range",
                        "min_range (" + minRange + ") exceeds range (" + range + ")"));
                return null;
            }
        }

        Double threshold = action.defaultThreshold();
        if (action.supportsThreshold() && obj.has("threshold")) {
            Double th = optFiniteDouble(obj, "threshold");
            if (th == null || th <= 0.0D || th > 1.0D) {
                problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/threshold",
                        "threshold must be finite in (0, 1]"));
                return null;
            }
            threshold = th;
        }

        int cooldown = action.defaultCooldown();
        if (obj.has("cooldown")) {
            Integer cd = optInt(obj, "cooldown");
            if (cd == null || cd < 20 || cd > 72_000) {
                problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/cooldown",
                        "cooldown must be integer in [20, 72000]"));
                return null;
            }
            cooldown = cd;
        }

        Integer amount = action.defaultAmount();
        if (action.supportsAmount() && obj.has("amount")) {
            Integer am = optInt(obj, "amount");
            if (am == null || am < 1 || am > 6) {
                problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/amount",
                        "amount must be integer in [1, 6]"));
                return null;
            }
            amount = am;
        }

        Integer windup = action.defaultWindup();
        Double safetyRadius = action.defaultSafetyRadius();
        if (action.supportsShotTuning()) {
            if (obj.has("windup")) {
                Integer w = optInt(obj, "windup");
                if (w == null || w < 0 || w > 100) {
                    problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/windup",
                            "windup must be integer in [0, 100]"));
                    return null;
                }
                windup = w;
            }
            if (obj.has("safety_radius")) {
                Double sr = optFiniteDouble(obj, "safety_radius");
                if (sr == null || sr < 0.0D || sr > 8.0D) {
                    problems.add(err(LESSONS_DIR, id, packId, "OUT_OF_RANGE", "/safety_radius",
                            "safety_radius must be finite in [0, 8]"));
                    return null;
                }
                // Shipped safety floor always applied (§11).
                safetyRadius = Math.max(action.defaultSafetyRadius(), sr);
            }
        }

        return new LessonDefinition(id, true, action, spell, titleKey, descKey, icon,
                minRange, range, threshold, cooldown, amount, windup, safetyRadius, starting);
    }

    // --- Resident role parser (§11 R09) ----------------------------------------------------------

    private static ResidentRole parseRole(ResourceLocation id, JsonObject obj,
                                          Map<ResourceLocation, LessonDefinition> lessons,
                                          List<TrainingCatalog.CatalogProblem> problems, String packId) {
        for (String key : obj.keySet()) {
            if (!ROLE_KEYS.contains(key)) {
                problems.add(err(ROLES_DIR, id, packId, "UNKNOWN_FIELD", "/" + key,
                        "unknown field '" + key + "' in resident_roles entry"));
                return null;
            }
        }
        Integer format = optInt(obj, "format");
        if (format == null || format != 1) {
            problems.add(err(ROLES_DIR, id, packId, "INVALID_FORMAT", "/format", "required format=1"));
            return null;
        }
        boolean enabled = optBool(obj, "enabled", true);
        if (!enabled && obj.size() <= 2 && !obj.has("professions")) {
            return ResidentRole.tombstone(id);
        }

        // Professions: 1..16 unique ResourceLocations.
        if (!obj.has("professions") || !obj.get("professions").isJsonArray()) {
            problems.add(err(ROLES_DIR, id, packId, "MISSING_PROFESSIONS", "/professions",
                    "required array of 1..16 profession IDs"));
            return null;
        }
        JsonArray profArr = obj.getAsJsonArray("professions");
        if (profArr.isEmpty() || profArr.size() > 16) {
            problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/professions",
                    "professions must contain 1..16 IDs"));
            return null;
        }
        Set<ResourceLocation> profSet = new LinkedHashSet<>();
        for (int i = 0; i < profArr.size(); i++) {
            JsonElement el = profArr.get(i);
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                problems.add(err(ROLES_DIR, id, packId, "INVALID_PROFESSION", "/professions/" + i,
                        "profession must be a string ResourceLocation"));
                return null;
            }
            ResourceLocation pid = ResourceLocation.tryParse(el.getAsString());
            if (pid == null) {
                problems.add(err(ROLES_DIR, id, packId, "INVALID_PROFESSION", "/professions/" + i,
                        "invalid profession id '" + el.getAsString() + "'"));
                return null;
            }
            if (!profSet.add(pid)) {
                problems.add(err(ROLES_DIR, id, packId, "DUPLICATE_PROFESSION", "/professions/" + i,
                        "duplicate profession id '" + pid + "'"));
                return null;
            }
        }

        String roleRaw = optString(obj, "role");
        ResidentRole.RoleKind roleKind;
        if ("civilian".equals(roleRaw)) {
            roleKind = ResidentRole.RoleKind.CIVILIAN;
        } else if ("defender".equals(roleRaw)) {
            roleKind = ResidentRole.RoleKind.DEFENDER;
        } else {
            problems.add(err(ROLES_DIR, id, packId, "INVALID_ROLE", "/role",
                    "role must be 'civilian' or 'defender'"));
            return null;
        }

        if (!enabled) {
            return ResidentRole.tombstone(id);
        }

        int priority = optInt(obj, "priority") == null ? 0 : optInt(obj, "priority");
        if (priority < -100 || priority > 100) {
            problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/priority",
                    "priority must be in [-100, 100]"));
            return null;
        }
        double chance = 0.0D;
        if (obj.has("chance")) {
            Double ch = optFiniteDouble(obj, "chance");
            if (ch == null || ch < 0.0D || ch > 1.0D) {
                problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/chance",
                        "chance must be finite in [0, 1]"));
                return null;
            }
            chance = ch;
        }
        double maxMana = 80.0D;
        if (obj.has("max_mana")) {
            Double mm = optFiniteDouble(obj, "max_mana");
            if (mm == null || mm < 1.0D || mm > 1000.0D) {
                problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/max_mana",
                        "max_mana must be finite in [1, 1000]"));
                return null;
            }
            maxMana = mm;
        }
        double manaRegen = 3.0D;
        if (obj.has("mana_regen")) {
            Double mr = optFiniteDouble(obj, "mana_regen");
            if (mr == null || mr < 0.0D || mr > 20.0D) {
                problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/mana_regen",
                        "mana_regen must be finite in [0, 20]"));
                return null;
            }
            manaRegen = mr;
        }

        // Subjects: up to 16 lesson IDs; unknown typo invalidates record, disabled tombstone is skipped (§11).
        List<ResourceLocation> subjects = new ArrayList<>();
        if (obj.has("subjects")) {
            if (!obj.get("subjects").isJsonArray()) {
                problems.add(err(ROLES_DIR, id, packId, "INVALID_SUBJECTS", "/subjects", "must be an array"));
                return null;
            }
            JsonArray subArr = obj.getAsJsonArray("subjects");
            if (subArr.size() > 16) {
                problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/subjects", "max 16 subjects"));
                return null;
            }
            for (int i = 0; i < subArr.size(); i++) {
                JsonElement el = subArr.get(i);
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                    problems.add(err(ROLES_DIR, id, packId, "INVALID_SUBJECT", "/subjects/" + i,
                            "subject must be a lesson ResourceLocation"));
                    return null;
                }
                ResourceLocation lid = ResourceLocation.tryParse(el.getAsString());
                if (lid == null) {
                    problems.add(err(ROLES_DIR, id, packId, "INVALID_SUBJECT", "/subjects/" + i,
                            "invalid lesson id '" + el.getAsString() + "'"));
                    return null;
                }
                LessonDefinition target = lessons.get(lid);
                if (target == null) {
                    problems.add(err(ROLES_DIR, id, packId, "UNKNOWN_LESSON_REF", "/subjects/" + i,
                            "references unknown field_lesson '" + lid + "'"));
                    return null;
                }
                if (!target.enabled()) {
                    // Deliberately disabled tombstone: skip cleanly with one info/warning note.
                    continue;
                }
                if (!subjects.contains(lid)) {
                    subjects.add(lid);
                }
            }
        }

        // Spells: up to 8 regular loadout rows; no civilian attack; chance > 0 requires >= 1 spell!
        List<LoadoutEntry> spells = new ArrayList<>();
        if (obj.has("spells")) {
            if (!obj.get("spells").isJsonArray()) {
                problems.add(err(ROLES_DIR, id, packId, "INVALID_SPELLS", "/spells", "must be an array"));
                return null;
            }
            JsonArray spellArr = obj.getAsJsonArray("spells");
            if (spellArr.size() > 8) {
                problems.add(err(ROLES_DIR, id, packId, "OUT_OF_RANGE", "/spells", "max 8 spells"));
                return null;
            }
            for (int i = 0; i < spellArr.size(); i++) {
                JsonElement el = spellArr.get(i);
                if (!el.isJsonObject()) {
                    problems.add(err(ROLES_DIR, id, packId, "INVALID_SPELL_ENTRY", "/spells/" + i,
                            "spell entry must be an object"));
                    return null;
                }
                LoadoutEntry entry = parseRoleSpell(id, roleKind, i, el.getAsJsonObject(), problems, packId);
                if (entry == null) {
                    return null;
                }
                spells.add(entry);
            }
        }
        if (chance > 0.0D && spells.isEmpty()) {
            problems.add(err(ROLES_DIR, id, packId, "EMPTY_ACTIVE_ROLE", "/spells",
                    "chance > 0 requires at least one permissible spell entry"));
            return null;
        }

        return new ResidentRole(id, true, List.copyOf(profSet), roleKind, priority, chance,
                maxMana, manaRegen, subjects, spells);
    }

    private static LoadoutEntry parseRoleSpell(ResourceLocation roleId, ResidentRole.RoleKind roleKind,
                                               int idx, JsonObject obj,
                                               List<TrainingCatalog.CatalogProblem> problems, String packId) {
        String ptr = "/spells/" + idx;
        for (String key : obj.keySet()) {
            if (!ROLE_SPELL_KEYS.contains(key)) {
                problems.add(err(ROLES_DIR, roleId, packId, "UNKNOWN_FIELD", ptr + "/" + key,
                        "unknown field '" + key + "' in resident role spell entry"));
                return null;
            }
        }
        String spellRaw = optString(obj, "spell");
        ResourceLocation spellId = spellRaw == null ? null : ResourceLocation.tryParse(spellRaw);
        if (spellId == null) {
            problems.add(err(ROLES_DIR, roleId, packId, "INVALID_SPELL", ptr + "/spell",
                    "required valid spell ResourceLocation"));
            return null;
        }
        String roleStr = optString(obj, "role");
        LoadoutEntry.Role entryRole;
        if ("attack".equalsIgnoreCase(roleStr)) {
            entryRole = LoadoutEntry.Role.ATTACK;
        } else if ("support".equalsIgnoreCase(roleStr)) {
            entryRole = LoadoutEntry.Role.SUPPORT;
        } else {
            problems.add(err(ROLES_DIR, roleId, packId, "INVALID_ENTRY_ROLE", ptr + "/role",
                    "role must be 'attack' or 'support'"));
            return null;
        }
        if (roleKind == ResidentRole.RoleKind.CIVILIAN && entryRole == LoadoutEntry.Role.ATTACK) {
            problems.add(err(ROLES_DIR, roleId, packId, "CIVILIAN_ATTACK_FORBIDDEN", ptr + "/role",
                    "civilian resident roles cannot declare attack spells"));
            return null;
        }

        CastIntent recipient = null;
        if (obj.has("recipient")) {
            String recRaw = optString(obj, "recipient");
            try {
                recipient = CastIntent.parse(recRaw);
            } catch (IllegalArgumentException ex) {
                problems.add(err(ROLES_DIR, roleId, packId, "INVALID_RECIPIENT", ptr + "/recipient",
                        "recipient must be enemy|self|ally|self_area"));
                return null;
            }
        }
        CastIntent resolved = RecipientPolicy.resolveIntent(spellId, entryRole, recipient);
        if (resolved == null) {
            problems.add(err(ROLES_DIR, roleId, packId, "INCOMPATIBLE_RECIPIENT", ptr + "/recipient",
                    "spell " + spellId + " is incompatible with role=" + entryRole + " recipient=" + recipient));
            return null;
        }

        int level = obj.has("level") ? (optInt(obj, "level") == null ? -1 : optInt(obj, "level")) : 1;
        if (level < 1 || level > 10) {
            problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/level", "level must be [1, 10]"));
            return null;
        }
        int weight = obj.has("weight") ? (optInt(obj, "weight") == null ? -1 : optInt(obj, "weight")) : 1;
        if (weight < 1 || weight > 100) {
            problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/weight", "weight must be [1, 100]"));
            return null;
        }

        double minRange = 0.0D;
        if (obj.has("min_range")) {
            Double v = optFiniteDouble(obj, "min_range");
            if (v == null || v < 0.0D || v > 64.0D) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/min_range", "invalid min_range"));
                return null;
            }
            minRange = v;
        }
        double maxRange = entryRole == LoadoutEntry.Role.ATTACK ? 16.0D : 8.0D;
        if (obj.has("max_range")) {
            Double v = optFiniteDouble(obj, "max_range");
            if (v == null || v < 0.0D || v > 64.0D || v < minRange) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/max_range", "invalid max_range"));
                return null;
            }
            maxRange = v;
        }
        double safetyRadius = entryRole == LoadoutEntry.Role.ATTACK ? 1.5D : 0.5D;
        if (obj.has("safety_radius")) {
            Double v = optFiniteDouble(obj, "safety_radius");
            if (v == null || v < 0.0D || v > 16.0D) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/safety_radius", "invalid safety_radius"));
                return null;
            }
            safetyRadius = entryRole == LoadoutEntry.Role.ATTACK ? Math.max(1.5D, v) : v;
        }

        Integer windup = obj.has("windup") ? optInt(obj, "windup") : (entryRole == LoadoutEntry.Role.ATTACK ? 12 : null);
        if (windup != null && (windup < 0 || windup > 200)) {
            problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/windup", "invalid windup"));
            return null;
        }
        Integer cooldown = obj.has("cooldown") ? optInt(obj, "cooldown") : null;
        if (cooldown != null && (cooldown < 20 || cooldown > 72_000)) {
            problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/cooldown", "cooldown must be [20, 72000]"));
            return null;
        }
        Double cooldownMult = obj.has("cooldown_multiplier") ? optFiniteDouble(obj, "cooldown_multiplier") : null;
        Integer castTime = obj.has("cast_time") ? optInt(obj, "cast_time") : null;
        Double castTimeMult = obj.has("cast_time_multiplier") ? optFiniteDouble(obj, "cast_time_multiplier") : null;
        Double castChance = obj.has("cast_chance") ? optFiniteDouble(obj, "cast_chance") : null;

        Double recHpAtMost = null;
        if (obj.has("recipient_health_at_most")) {
            if (resolved != CastIntent.ALLY) {
                problems.add(err(ROLES_DIR, roleId, packId, "UNUSED_PROPERTY", ptr + "/recipient_health_at_most",
                        "recipient_health_at_most is valid only for ally support"));
                return null;
            }
            recHpAtMost = optFiniteDouble(obj, "recipient_health_at_most");
            if (recHpAtMost == null || recHpAtMost <= 0.0D || recHpAtMost > 1.0D) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/recipient_health_at_most",
                        "must be finite in (0, 1]"));
                return null;
            }
        }
        Double allyRadius = null;
        if (obj.has("ally_radius")) {
            if (resolved != CastIntent.ALLY) {
                problems.add(err(ROLES_DIR, roleId, packId, "UNUSED_PROPERTY", ptr + "/ally_radius",
                        "ally_radius is valid only for ally support"));
                return null;
            }
            allyRadius = optFiniteDouble(obj, "ally_radius");
            if (allyRadius == null || allyRadius < 1.0D || allyRadius > 12.0D) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/ally_radius",
                        "must be finite in [1, 12]"));
                return null;
            }
        }

        LoadoutEntry.ResidentTrigger trigger = LoadoutEntry.ResidentTrigger.ORDINARY;
        if (obj.has("trigger")) {
            try {
                trigger = LoadoutEntry.ResidentTrigger.parse(optString(obj, "trigger"));
            } catch (IllegalArgumentException ex) {
                problems.add(err(ROLES_DIR, roleId, packId, "INVALID_TRIGGER", ptr + "/trigger", ex.getMessage()));
                return null;
            }
            if (trigger != LoadoutEntry.ResidentTrigger.ORDINARY && resolved != CastIntent.SELF) {
                problems.add(err(ROLES_DIR, roleId, packId, "INVALID_TRIGGER", ptr + "/trigger",
                        trigger.jsonValue() + " requires self support"));
                return null;
            }
        }
        Double selfThreshold = null;
        if (obj.has("self_threshold")) {
            if (resolved != CastIntent.SELF) {
                problems.add(err(ROLES_DIR, roleId, packId, "UNUSED_PROPERTY", ptr + "/self_threshold",
                        "self_threshold requires self support"));
                return null;
            }
            selfThreshold = optFiniteDouble(obj, "self_threshold");
            if (selfThreshold == null || selfThreshold <= 0.0D || selfThreshold > 1.0D) {
                problems.add(err(ROLES_DIR, roleId, packId, "OUT_OF_RANGE", ptr + "/self_threshold",
                        "self_threshold must be finite in (0, 1]"));
                return null;
            }
        }

        return new LoadoutEntry(spellId, level, weight, minRange, maxRange, safetyRadius, entryRole,
                castChance, cooldown, cooldownMult, castTime, castTimeMult, windup, null,
                false, List.of(), LoadoutEntry.HandRequirement.EITHER,
                resolved, recHpAtMost, allyRadius, trigger, selfThreshold);
    }

    // --- Strict JSON parser (rejects duplicate keys & trailing garbage) --------------------------

    static JsonObject parseStrictObject(String text) {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            JsonElement root = readStrictElement(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new JsonParseException("trailing content after JSON root");
            }
            if (!root.isJsonObject()) {
                throw new JsonParseException("root must be a JSON object");
            }
            return root.getAsJsonObject();
        } catch (IOException ex) {
            throw new JsonParseException(ex.getMessage(), ex);
        }
    }

    private static JsonElement readStrictElement(JsonReader reader) throws IOException {
        JsonToken token = reader.peek();
        return switch (token) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                JsonObject obj = new JsonObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (obj.has(name)) {
                        throw new JsonParseException("duplicate JSON key '" + name + "'");
                    }
                    obj.add(name, readStrictElement(reader));
                }
                reader.endObject();
                yield obj;
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                JsonArray arr = new JsonArray();
                while (reader.hasNext()) {
                    arr.add(readStrictElement(reader));
                }
                reader.endArray();
                yield arr;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> {
                String raw = reader.nextString();
                double d = Double.parseDouble(raw);
                if (!Double.isFinite(d)) {
                    throw new JsonParseException("non-finite number '" + raw + "'");
                }
                if (raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0) {
                    try {
                        yield new JsonPrimitive(Long.parseLong(raw));
                    } catch (NumberFormatException ignored) {}
                }
                yield new JsonPrimitive(d);
            }
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield com.google.gson.JsonNull.INSTANCE;
            }
            default -> throw new JsonParseException("unexpected token " + token);
        };
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int read;
        int total = 0;
        while ((read = in.read(buf)) >= 0) {
            int keep = Math.min(read, maxBytes - total);
            if (keep > 0) {
                out.write(buf, 0, keep);
                total += keep;
            }
            if (total >= maxBytes) {
                break;
            }
        }
        return out.toByteArray();
    }

    private static String decodeStrictUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString();
    }

    private static TrainingCatalog.CatalogProblem err(String cat, ResourceLocation id, String packId,
                                                      String code, String ptr, String msg) {
        return new TrainingCatalog.CatalogProblem(cat, id, packId, LoadoutProblem.error(code, ptr, msg));
    }

    private static String optString(JsonObject obj, String key) {
        if (!obj.has(key)) return null;
        JsonElement el = obj.get(key);
        return (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) ? el.getAsString() : null;
    }

    private static boolean optBool(JsonObject obj, String key, boolean def) {
        if (!obj.has(key)) return def;
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
            return el.getAsBoolean();
        }
        throw new JsonParseException("expected boolean at /" + key);
    }

    private static Integer optInt(JsonObject obj, String key) {
        if (!obj.has(key)) return null;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double d = el.getAsDouble();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            return null;
        }
        return (int) d;
    }

    private static Double optFiniteDouble(JsonObject obj, String key) {
        if (!obj.has(key)) return null;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double d = el.getAsDouble();
        return Double.isFinite(d) ? d : null;
    }
}
