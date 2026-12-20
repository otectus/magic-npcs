# ADR-0015: Field Lessons, Overworld Persistence, and Bounded Wire Protocol

## Context
0.9.2 adds survival mentorship, practical care without Iron's Spellbooks, and durable mana/cooldown
accounting across entity unloads and school swaps.

## Decision
1. **Overworld `SavedData` (`magicnpcs_field`, schema 1)**: Stores player knowledge/opt-in/social
   caps, actor seeds/lessons/wraps/locks, and actor economy snapshots/deadlines using the Overworld's
   monotonic `getGameTime()`. Future schemas open read-only; malformed records quarantine without
   discarding valid data; vacant records compact in batches of 64 every 1,200 ticks.
2. **Finite lesson enum (`LessonAction`)**: Datapacks under `field_lessons/` and `resident_roles/`
   tune bounded numeric parameters on the 8 reviewed actions with strict key/size/duplicate-key
   validation and paired reload rollback.
3. **Bounded `SimpleChannel` (`magicnpcs:tome`, protocol `"1"`)**: 5 packets with hard pre-decode
   size bounds (16 KiB S2C, 512 B C2S), server-issued tokens with 600t TTL, single-use previews,
   and 8 reads / 2 mutations per 20t sender throttling.
