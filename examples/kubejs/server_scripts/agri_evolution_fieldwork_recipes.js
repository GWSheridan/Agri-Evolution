ServerEvents.recipes(event => {
  event.shaped('kubejs:agri_field_trowel', ['II', 'S '], {
    I: 'minecraft:iron_ingot',
    S: 'minecraft:stick'
  }).id('kubejs:agri_field_trowel')

  event.shapeless('2x kubejs:agri_copper_binding', [
    'minecraft:copper_block',
    'minecraft:string'
  ]).id('kubejs:agri_copper_bindings')

  event.shapeless('3x kubejs:agri_amethyst_binding', [
    'minecraft:amethyst_block',
    'minecraft:string'
  ]).id('kubejs:agri_amethyst_bindings')
})
