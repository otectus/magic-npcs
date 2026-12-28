# Worked Field Lesson Records (`data/<ns>/field_lessons/*.json`)

All eight shipped field lessons are generated under
`src/generated/resources/data/magicnpcs/field_lessons/` and parsed by `TrainingReloadListener`
(strict UTF-8, duplicate-key rejection, unknown-key rejection, 32 KiB per-file limit, max 256
lessons, atomic paired publish with `resident_roles`). Pack authors may override any built-in ID,
disable one cleanly with a complete tombstone `{"format": 1, "enabled": false}`, or add alternate
tuned variants sharing the same finite `action` enum value. Run `/magicnpcs training validate`
in-game after `/reload` to verify changes.

## Practical Lessons (Iron's-free)

### `dress_wounds.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "dress_wounds",
  "title": "lesson.magicnpcs.dress_wounds.title",
  "description": "lesson.magicnpcs.dress_wounds.description",
  "icon": "magicnpcs:textures/gui/lessons/dress_wounds.png",
  "range": 4,
  "threshold": 0.5,
  "amount": 4,
  "cooldown": 600,
  "starting": true
}
```

### `put_out_flames.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "put_out_flames",
  "title": "lesson.magicnpcs.put_out_flames.title",
  "description": "lesson.magicnpcs.put_out_flames.description",
  "icon": "magicnpcs:textures/gui/lessons/put_out_flames.png",
  "range": 5,
  "cooldown": 200,
  "starting": true
}
```

## Magical Lessons (Iron's-backed)

### `second_wind.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "second_wind",
  "spell": "irons_spellbooks:heal",
  "title": "lesson.magicnpcs.second_wind.title",
  "description": "lesson.magicnpcs.second_wind.description",
  "icon": "magicnpcs:textures/gui/lessons/second_wind.png",
  "threshold": 0.4,
  "cooldown": 600,
  "starting": false
}
```

### `bark_guard.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "bark_guard",
  "spell": "irons_spellbooks:oakskin",
  "title": "lesson.magicnpcs.bark_guard.title",
  "description": "lesson.magicnpcs.bark_guard.description",
  "icon": "magicnpcs:textures/gui/lessons/bark_guard.png",
  "threshold": 0.75,
  "cooldown": 1800,
  "starting": false
}
```

### `helping_hand.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "helping_hand",
  "spell": "irons_spellbooks:blessing_of_life",
  "title": "lesson.magicnpcs.helping_hand.title",
  "description": "lesson.magicnpcs.helping_hand.description",
  "icon": "magicnpcs:textures/gui/lessons/helping_hand.png",
  "min_range": 2,
  "range": 8,
  "threshold": 0.65,
  "cooldown": 600,
  "starting": false
}
```

### `clear_shot.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "clear_shot",
  "spell": "irons_spellbooks:magic_missile",
  "title": "lesson.magicnpcs.clear_shot.title",
  "description": "lesson.magicnpcs.clear_shot.description",
  "icon": "magicnpcs:textures/gui/lessons/clear_shot.png",
  "min_range": 5,
  "range": 16,
  "safety_radius": 1.5,
  "windup": 10,
  "cooldown": 100,
  "starting": false
}
```

### `mark_threat.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "mark_threat",
  "spell": "irons_spellbooks:guiding_bolt",
  "title": "lesson.magicnpcs.mark_threat.title",
  "description": "lesson.magicnpcs.mark_threat.description",
  "icon": "magicnpcs:textures/gui/lessons/mark_threat.png",
  "min_range": 5,
  "range": 18,
  "safety_radius": 1.5,
  "windup": 12,
  "cooldown": 240,
  "starting": false
}
```

### `cold_retreat.json`
```json
{
  "format": 1,
  "enabled": true,
  "action": "cold_retreat",
  "spell": "irons_spellbooks:icicle",
  "title": "lesson.magicnpcs.cold_retreat.title",
  "description": "lesson.magicnpcs.cold_retreat.description",
  "icon": "magicnpcs:textures/gui/lessons/cold_retreat.png",
  "min_range": 4,
  "range": 12,
  "threshold": 0.6,
  "safety_radius": 1.5,
  "windup": 8,
  "cooldown": 140,
  "starting": false
}
```
