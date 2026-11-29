StartupEvents.registry('item', event => {
  const tool = 'kubejs:agri_field_trowel'
  const focus = 'kubejs:agri_field_focus'
  const harvest = 'kubejs:agri_harvest_focus'
  const copper = 'kubejs:agri_copper_binding'
  const amethyst = 'kubejs:agri_amethyst_binding'

  // Effect duration, amplifier, durability cost, cooldown, and whether crouching is required.
  AgriEvolution.registerAbility(focus, 'use', 'minecraft:speed', 80, 0, 1, 60, true)
  AgriEvolution.registerAbility(harvest, 'harvest', 'minecraft:haste', 80, 0, 1, 60, false)

  event.create(tool, 'agri_evolution:farming_tool')
    .displayName('Field Trowel')
    .texture('agri_evolution:item/trowel_empty')
    .maxDamage(128)
  AgriEvolution.registerTool(tool, 'till', focus, harvest)

  event.create(copper).displayName('Copper Binding').texture('minecraft:item/copper_ingot')
  event.create(amethyst).displayName('Amethyst Binding').texture('minecraft:item/amethyst_shard')
  AgriEvolution.registerBasinUpgrade(copper, 2, 2)
  AgriEvolution.registerBasinUpgrade(amethyst, 3, 3)

  AgriEvolution.registerSurface('kubejs:agri_till_calcite', 'till', 'minecraft:calcite', 'minecraft:farmland')
  AgriEvolution.registerSurface('kubejs:agri_rake_gravel', 'rake', 'minecraft:gravel', 'minecraft:coarse_dirt')
  AgriEvolution.registerSpannerProperty('kubejs:agri_lay_oak_log', 'minecraft:oak_log', 'axis', 'x')
})
