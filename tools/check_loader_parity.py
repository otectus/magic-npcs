#!/usr/bin/env python3
"""
Dual-loader parity verification for Magic NPCs (Forge 1.20.1 <-> NeoForge 1.21.1).

Verifies logical option parity, public command paths, content identifiers, datapack schema keys,
shipped built-in Iron's + add-on spell manifests, localization keys, API classes, unit test suites,
datapack samples (including 1.20.1 pack_format 15 vs 1.21.1 pack_format 48), and GameTest method
coverage between the Forge 1.20.1 root checkout and the paired NeoForge 1.21.1 worktree.

Usage:
    python3 tools/check_loader_parity.py [--forge <dir>] [--neoforge <dir>]
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys
from typing import Iterable


def read_properties(path: pathlib.Path) -> dict[str, str]:
    props: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip()
    return props


def list_json_stems(directory: pathlib.Path) -> set[str]:
    if not directory.is_dir():
        return set()
    return {p.relative_to(directory).as_posix() for p in directory.rglob("*.json")}


def extract_regex_set(path: pathlib.Path, pattern: str) -> set[str]:
    text = path.read_text(encoding="utf-8")
    return set(re.findall(pattern, text))


def extract_spell_manifest_rows(path: pathlib.Path) -> dict[str, str]:
    text = path.read_text(encoding="utf-8")
    # Matches: map.put("magic_missile", SpellCapability.DIRECT); or put(m, "foo", DIRECT);
    rows: dict[str, str] = {}
    for m in re.finditer(r'"([a-z0-9_]+)"\s*,\s*(?:SpellCapability\.)?([A-Z_]+)', text):
        spell_path, cap = m.group(1), m.group(2)
        if cap in {
            "DIRECT", "TARGET_ENTITY", "TARGET_AREA", "GROUND_AOE_FORWARD", "SUMMON",
            "ADDON_DEFAULT", "MULTI_TARGET", "SPECIAL_PREPARATION", "PLAYER_ONLY",
            "UTILITY_NON_COMBAT", "UNVERIFIED",
        }:
            rows[spell_path] = cap
    return rows


def extract_gametest_methods(path: pathlib.Path) -> set[str]:
    text = path.read_text(encoding="utf-8")
    return set(re.findall(r"@GameTest[^\n]*\n\s*public static void (\w+)\s*\(", text))


def diff_sets(label: str, forge_set: set[str], neo_set: set[str], problems: list[str],
              forge_only_allowed: Iterable[str] = (), neo_only_allowed: Iterable[str] = ()) -> str:
    f_only = sorted(forge_set - neo_set - set(forge_only_allowed))
    n_only = sorted(neo_set - forge_set - set(neo_only_allowed))
    if f_only:
        problems.append(f"{label}: present on Forge only ({len(f_only)}): {', '.join(f_only[:10])}")
    if n_only:
        problems.append(f"{label}: present on NeoForge only ({len(n_only)}): {', '.join(n_only[:10])}")
    status = "OK" if not f_only and not n_only else "DRIFT"
    return f"  [{status}] {label}: Forge={len(forge_set)}, NeoForge={len(neo_set)}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Magic NPCs Forge 1.20.1 <-> NeoForge 1.21.1 parity.")
    default_root = pathlib.Path(__file__).resolve().parents[1]
    if default_root.name == "neoforge-1.21.1":
        default_forge = default_root.parent
        default_neo = default_root
    else:
        default_forge = default_root
        default_neo = default_root / "neoforge-1.21.1"
    parser.add_argument("--forge", type=pathlib.Path, default=default_forge)
    parser.add_argument("--neoforge", type=pathlib.Path, default=default_neo)
    args = parser.parse_args()

    forge = args.forge.resolve()
    neo = args.neoforge.resolve()
    if not (forge / "gradle.properties").is_file() or not (neo / "gradle.properties").is_file():
        print(f"ERROR: Could not locate paired checkouts: forge={forge}, neoforge={neo}", file=sys.stderr)
        return 2

    problems: list[str] = []
    report: list[str] = [
        "Magic NPCs Dual-Loader Parity Audit",
        f"  Forge 1.20.1   : {forge}",
        f"  NeoForge 1.21.1: {neo}",
    ]

    # 1. Version & identity metadata
    f_props = read_properties(forge / "gradle.properties")
    n_props = read_properties(neo / "gradle.properties")
    for key in ("mod_id", "mod_name", "mod_license", "mod_version"):
        fv, nv = f_props.get(key), n_props.get(key)
        if fv != nv:
            problems.append(f"gradle.properties[{key}]: Forge='{fv}' != NeoForge='{nv}'")
    ver = f_props.get("mod_version", "")
    for name, root in (("Forge", forge), ("NeoForge", neo)):
        heading = next((l for l in (root / "CHANGELOG.md").read_text(encoding="utf-8").splitlines()
                        if l.startswith("## ")), "")
        if ver and ver not in heading:
            problems.append(f"{name} CHANGELOG.md top heading '{heading}' does not match mod_version '{ver}'")
    report.append(f"  [{'OK' if f_props.get('mod_version') == n_props.get('mod_version') else 'DRIFT'}] "
                  f"mod_version: Forge={f_props.get('mod_version')}, NeoForge={n_props.get('mod_version')}")

    # 2. Config translation keys in MagicNpcsConfig.java
    cfg_rel = "src/main/java/com/otectus/magicnpcs/config/MagicNpcsConfig.java"
    f_cfg = extract_regex_set(forge / cfg_rel, r'\.translation\(TKEY \+ "([^"]+)"\)')
    n_cfg = extract_regex_set(neo / cfg_rel, r'\.translation\(TKEY \+ "([^"]+)"\)')
    report.append(diff_sets("config keys", f_cfg, n_cfg, problems))

    # 3. Localization keys in en_us.json
    lang_rel = "src/main/resources/assets/magicnpcs/lang/en_us.json"
    f_lang = set(json.loads((forge / lang_rel).read_text(encoding="utf-8")).keys())
    n_lang = set(json.loads((neo / lang_rel).read_text(encoding="utf-8")).keys())
    report.append(diff_sets("en_us.json keys", f_lang, n_lang, problems))

    # 4. Public command paths in DocumentedCommandsTest.java (KNOWN_PATHS block)
    cmd_rel = "src/test/java/com/otectus/magicnpcs/command/DocumentedCommandsTest.java"
    def extract_known_paths(path: pathlib.Path) -> set[str]:
        txt = path.read_text(encoding="utf-8")
        m = re.search(r"KNOWN_PATHS\s*=\s*Set\.of\((.*?)\);", txt, re.S)
        if not m:
            return set()
        return set(re.findall(r'"([^"]*)"', m.group(1)))
    f_cmds = extract_known_paths(forge / cmd_rel)
    n_cmds = extract_known_paths(neo / cmd_rel)
    report.append(diff_sets("documented commands", f_cmds, n_cmds, problems))

    # 5. Content JSON identifiers (exact equality for loader-neutral folders; plural/singular mapping for vanilla folders)
    for folder in ("field_lessons", "resident_roles", "spellcasters", "builtin_addon_manifests"):
        f_dir = forge / "src/main/resources/data/magicnpcs" / folder
        n_dir = neo / "src/main/resources/data/magicnpcs" / folder
        if not f_dir.is_dir():
            f_dir = forge / "src/generated/resources/data/magicnpcs" / folder
        if not n_dir.is_dir():
            n_dir = neo / "src/generated/resources/data/magicnpcs" / folder
        f_set = list_json_stems(f_dir)
        n_set = list_json_stems(n_dir)
        report.append(diff_sets(f"data/{folder}", f_set, n_set, problems))
        for stem in sorted(f_set & n_set):
            fj = json.loads((f_dir / stem).read_text(encoding="utf-8"))
            nj = json.loads((n_dir / stem).read_text(encoding="utf-8"))
            if fj != nj:
                problems.append(f"data/{folder}/{stem}: JSON content differs between Forge and NeoForge")

    for f_sub, n_sub, label in (
        ("src/generated/resources/data/magicnpcs/recipes", "src/generated/resources/data/magicnpcs/recipe", "recipes"),
        ("src/generated/resources/data/magicnpcs/advancements", "src/generated/resources/data/magicnpcs/advancement", "advancements"),
        ("src/generated/resources/data/magicnpcs/tags/items", "src/generated/resources/data/magicnpcs/tags/item", "item tags"),
        ("src/main/resources/data/guidetome/tags/items", "src/main/resources/data/guidetome/tags/item", "guidetome tag"),
    ):
        report.append(diff_sets(label, list_json_stems(forge / f_sub), list_json_stems(neo / n_sub), problems))

    # 6. Built-in Iron's SpellManifest.java rows
    sm_rel = "src/main/java/com/otectus/magicnpcs/integration/irons/SpellManifest.java"
    f_sm = extract_spell_manifest_rows(forge / sm_rel)
    n_sm = extract_spell_manifest_rows(neo / sm_rel)
    report.append(diff_sets("SpellManifest Iron's rows", set(f_sm), set(n_sm), problems))
    for spell, cap in sorted(f_sm.items()):
        if n_sm.get(spell) != cap:
            problems.append(f"SpellManifest[{spell}]: Forge={cap} != NeoForge={n_sm.get(spell)}")

    # 7. Datapack schema files (LoadoutSchema, LoadoutPhase, CastCondition)
    for rel in (
        "src/main/java/com/otectus/magicnpcs/core/loadout/LoadoutSchema.java",
        "src/main/java/com/otectus/magicnpcs/core/loadout/LoadoutPhase.java",
        "src/main/java/com/otectus/magicnpcs/core/loadout/CastCondition.java",
    ):
        f_txt = (forge / rel).read_text(encoding="utf-8")
        n_txt = (neo / rel).read_text(encoding="utf-8")
        same = f_txt == n_txt
        if not same:
            problems.append(f"schema file differs: {rel}")
        report.append(f"  [{'OK' if same else 'DRIFT'}] schema {pathlib.Path(rel).name}: exact match={same}")

    # 8. Datapack samples + pack_format check (15 on Forge 1.20.1, 48 on NeoForge 1.21.1)
    f_samples = {p.name for p in (forge / "datapack_samples").iterdir() if p.is_dir()}
    n_samples = {p.name for p in (neo / "datapack_samples").iterdir() if p.is_dir()}
    report.append(diff_sets("datapack_samples", f_samples, n_samples, problems))
    for s in sorted(f_samples & n_samples):
        f_meta = json.loads((forge / "datapack_samples" / s / "pack.mcmeta").read_text(encoding="utf-8"))
        n_meta = json.loads((neo / "datapack_samples" / s / "pack.mcmeta").read_text(encoding="utf-8"))
        if f_meta.get("pack", {}).get("pack_format") != 15:
            problems.append(f"Forge sample {s}: expected pack_format 15, got {f_meta}")
        if n_meta.get("pack", {}).get("pack_format") != 48:
            problems.append(f"NeoForge sample {s}: expected pack_format 48, got {n_meta}")

    # 9. Public API classes
    api_dir = "src/main/java/com/otectus/magicnpcs/api"
    f_api = {p.relative_to(forge / api_dir).as_posix() for p in (forge / api_dir).rglob("*.java")}
    n_api = {p.relative_to(neo / api_dir).as_posix() for p in (neo / api_dir).rglob("*.java")}
    report.append(diff_sets("public API classes", f_api, n_api, problems))

    # 10. JUnit unit test classes & GameTest methods
    f_tests = {p.relative_to(forge / "src/test/java").as_posix() for p in (forge / "src/test/java").rglob("*.java")}
    n_tests = {p.relative_to(neo / "src/test/java").as_posix() for p in (neo / "src/test/java").rglob("*.java")}
    report.append(diff_sets("unit test classes", f_tests, n_tests, problems))

    gt_rel = "src/main/java/com/otectus/magicnpcs/gametest/MagicNpcsGameTests.java"
    f_gt = extract_gametest_methods(forge / gt_rel)
    n_gt = extract_gametest_methods(neo / gt_rel)
    report.append(diff_sets("MagicNpcsGameTests methods", f_gt, n_gt, problems))

    cnpc_gt_rel = "src/main/java/com/otectus/magicnpcs/compat/customnpcs/gametest/CustomNpcsCompatGameTests.java"
    f_cgt = extract_gametest_methods(forge / cnpc_gt_rel)
    n_cgt = extract_gametest_methods(neo / cnpc_gt_rel)
    report.append(diff_sets("CustomNpcsCompatGameTests methods", f_cgt, n_cgt, problems))

    # 11. Built-in pack.mcmeta formats (MN-AUD-021)
    f_pack = json.loads((forge / "src/main/resources/pack.mcmeta").read_text(encoding="utf-8")).get("pack", {})
    n_pack = json.loads((neo / "src/main/resources/pack.mcmeta").read_text(encoding="utf-8")).get("pack", {})
    if f_pack.get("pack_format") != 15 or f_pack.get("forge:data_pack_format", 15) != 15:
        problems.append(f"Forge pack.mcmeta expected pack_format=15 & forge:data_pack_format=15, got {f_pack}")
    if n_pack.get("pack_format") != 34 or n_pack.get("neoforge:data_pack_format") != 48:
        problems.append(f"NeoForge pack.mcmeta expected pack_format=34 & neoforge:data_pack_format=48, got {n_pack}")
    report.append("  [OK] built-in pack.mcmeta formats" if not any("pack.mcmeta" in p for p in problems)
                  else "  [DRIFT] built-in pack.mcmeta formats")

    # 12. Documentation manifest coverage & NeoForge 1.21.1 doc-lint (MN-AUD-013, MN-AUD-022)
    for label, root in (("Forge", forge), ("NeoForge", neo)):
        manifest = json.loads((root / "docs/manifest.json").read_text(encoding="utf-8"))
        indexed = {g["file"] for g in manifest.get("guides", [])}
        actual_guides = {
            p.relative_to(root / "docs").as_posix()
            for p in (root / "docs").rglob("*.md")
            if p.relative_to(root / "docs").as_posix() != "README.md"
            and not p.relative_to(root / "docs").as_posix().startswith("adr/")
        }
        missing_docs = sorted(actual_guides - indexed)
        if missing_docs:
            problems.append(f"{label} docs/manifest.json is missing guides: {', '.join(missing_docs)}")

    neo_forbidden_doc_patterns = (
        ("MinecraftForge.EVENT_BUS", re.compile(r"MinecraftForge\.EVENT_BUS")),
        ("forge:conditional", re.compile(r"(?<![a-z])forge:conditional")),
        ("forge:data_pack_format", re.compile(r"(?<![a-z])forge:data_pack_format")),
        ("data/magicnpcs/recipes/", re.compile(r"data/magicnpcs/recipes/")),
        ("data/magicnpcs/tags/items/", re.compile(r"data/magicnpcs/tags/items/")),
    )
    for md in sorted((neo / "docs").rglob("*.md")):
        rel_md = md.relative_to(neo).as_posix()
        if rel_md.startswith("docs/adr/"):
            continue
        txt = md.read_text(encoding="utf-8")
        for tok, pat in neo_forbidden_doc_patterns:
            if pat.search(txt):
                problems.append(f"NeoForge {rel_md} contains 1.20.1 token '{tok}'")
    report.append("  [OK] docs manifest & NeoForge 1.21.1 doc-lint"
                  if not any("docs/" in p or "NeoForge docs" in p for p in problems)
                  else "  [DRIFT] docs manifest & NeoForge 1.21.1 doc-lint")

    print("\n".join(report))
    if problems:
        print(f"\nPARITY FAILED ({len(problems)} issue(s)):")
        for p in problems:
            print(f"  - {p}")
        return 1
    print("\nPARITY OK: Forge 1.20.1 and NeoForge 1.21.1 are in full contract parity.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
