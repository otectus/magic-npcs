# The School Tome (alongside Field Wraps) lets players inspect and train allies.
# Right-click an NPC to open Inspect, sneak-right-click to jump to Teach (with preview
# and confirmation, including Stop casting), or use in the air to open Field notes.
# Toggle the item's interaction with schools.control.itemEnabled.

give @s magicnpcs:school_tome 1
tellraw @s {"text":"Right-click an NPC to inspect, sneak-right-click to teach, or use in the air for field notes.","color":"gray"}
