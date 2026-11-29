# KubeJS support

Agri Evolution 1.6.2 adds opt-in KubeJS hooks for Minecraft 1.21.1 on NeoForge. Install KubeJS and its Rhino dependency alongside Agri Evolution. The examples were tested with KubeJS `2101.7.2-build.381` and Rhino `2101.2.7-build.81`. [KubeJS downloads](https://www.curseforge.com/minecraft/mc-mods/kubejs/files/all)

Upstream KubeJS only ships a NeoForge build for Minecraft 1.21.1. The Forge and Fabric builds of Agri Evolution support the [Java Developer API](DEVELOPER_API.md) on that Minecraft version. [KubeJS loader support](https://kubejs.com/wiki/other/source-code)

## Install the example scripts

1. Copy [agri_evolution_fieldwork.js](../examples/kubejs/startup_scripts/agri_evolution_fieldwork.js) into `kubejs/startup_scripts/`.
2. Copy [agri_evolution_fieldwork_recipes.js](../examples/kubejs/server_scripts/agri_evolution_fieldwork_recipes.js) into `kubejs/server_scripts/` for the crafting recipes.
3. Use the same startup script on the client and server. Restart both after changing item or hook registrations.

The Field Trowel tills calcite, gives Speed when crouch-used on another block, and grants Haste after harvesting a mature Agri crop in Survival. Its surface rule takes priority over the Speed ability. An Agri trowel can also till the calcite while crouching. An Agri rake can work gravel into coarse dirt, and the Spanner can turn an oak log onto its X axis. Crouch-use two Copper Bindings on a Mk I Irrigation Basin, then three Amethyst Bindings on the Mk II basin.

## Register your own tools and rules

Use the `AgriEvolution` binding from a startup script. The example puts the calls inside `StartupEvents.registry('item', ...)`. Use namespaced IDs such as `kubejs:agri_field_trowel` and register abilities before assigning them to a tool.

| Method | Behaviour |
| --- | --- |
| `registerTool(item, action, useAbility, harvestAbility)` | Assigns a surface action and abilities to a tool created with `event.create(id, 'agri_evolution:farming_tool')`. Use `null` for each unused hook. Actions are `till`, `rake` or `adjust`. |
| `registerBasinUpgrade(item, tier, count)` | Registers an alternate item for basin Mk II or Mk III. The tier order, permissions, water and item consumption use the normal basin rules. |
| `registerAbility(id, trigger, effect, durationTicks, amplifier, durability, cooldownTicks, sneakingOnly)` | Grants a status effect on `use` or `harvest`. A successful effect applies the declared durability cost and item cooldown. |
| `registerSurface(id, action, source, target)` | Proposes the target block's default state for a `till` or `rake` action. |
| `registerSpannerProperty(id, block, property, value)` | Sets one property on a block for the `adjust` action, preserving its other properties. |

The script helpers use the Developer API's permissions, reach checks, cooldowns and block entity protections. Agri Evolution's built-in actions still take priority. Give each action and source block a single rule. An ability's duration is 1–12,000 ticks, cooldown is 1–1,200 ticks, amplifier is 0–4, and durability cost is 0–64. Set the tool's `maxDamage` high enough for any ability with a durability cost.
