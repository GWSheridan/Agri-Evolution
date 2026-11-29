# Developer API

API version 1 is available on NeoForge, Forge and Fabric for Minecraft 1.21.1. Compile against the Agri Evolution JAR for your loader in a Mojang-mapped Java 21 environment. For a remapped Fabric development environment, declare the Fabric JAR as a Loom mod dependency so Loom can remap it for development.

Declare `agri_evolution` as a required dependency in your mod descriptor. Start with Agri Evolution 1.6.1 or later and install matching versions of the mod and add-on on both sides. Check `AgriEvolutionApi.VERSION` when supporting more than one API version.

Call the methods in `com.agrievolution.api.AgriEvolutionApi` during common mod startup on both sides. Use your add-on's namespace for its item IDs and definition IDs. Registry references are IDs, so an item or block can be registered through your loader's usual deferred registration. Register abilities before attaching them to equipment. Duplicate definitions and conflicting rules for the same action and source block throw an error.

## Equipment, abilities and surfaces

Register a tool against its item ID. In the item's `useOn` override, let Agri Evolution try the registered action. Return your normal fallback when the result is `PASS`.

```java
import com.agrievolution.api.AgriEvolutionApi;
import com.agrievolution.api.AgriEvolutionApi.*;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;

// In common mod initialization, after declaring these items in your registry:
var trowel = ResourceLocation.parse("fieldwork:field_trowel");
var fieldFocus = ResourceLocation.parse("fieldwork:field_focus");
var harvestFocus = ResourceLocation.parse("fieldwork:harvest_focus");
AgriEvolutionApi.registerAbility(fieldFocus, new Ability(Trigger.USE, 1, 60, context ->
        context.sneaking() ? Optional.of(new Effect(ResourceLocation.parse("minecraft:speed"), 80, 0))
                : Optional.empty()));
AgriEvolutionApi.registerAbility(harvestFocus, new Ability(Trigger.HARVEST, 1, 60, context ->
        Optional.of(new Effect(ResourceLocation.parse("minecraft:haste"), 80, 0))));
AgriEvolutionApi.registerEquipment(trowel, new Equipment(SurfaceAction.TILL, fieldFocus, harvestFocus));
AgriEvolutionApi.registerSurface(ResourceLocation.parse("fieldwork:rooted_soil"), SurfaceAction.TILL,
        ResourceLocation.parse("fieldwork:rooted_soil"),
        context -> Optional.of(Blocks.FARMLAND.defaultBlockState()));

// In FieldTrowelItem:
@Override
public InteractionResult useOn(UseOnContext context) {
    var result = AgriEvolutionApi.useEquipment(context);
    return result == InteractionResult.PASS ? super.useOn(context) : result;
}
```

The dispatcher tries the surface rule before the item's use ability. A registered tilling rule can also be used by an Agri trowel with sneak-right-click after its native tilling rules. Agri rakes try `RAKE` when there is no usual soil care action, and the Spanner tries `ADJUST` after its built-in interactions. Tilling needs clearance above the block and a face other than the underside. Spanner adjustments can change properties of the same block.

The server evaluates callbacks. The surface callback receives the original block state, clicked face, overhead clearance and sneaking state. It may propose a replacement at the same location. Agri Evolution checks reach, build permissions, world borders, survival and block entity safety before applying it. A successful surface change costs one durability on damageable tools and applies a 10-tick item cooldown. Return `Optional.empty()` to leave the surface alone.

`USE` runs when the add-on tool is right-clicked on a block. `HARVEST` runs after the player breaks a mature Agri Evolution crop in Survival with the registered tool in the main hand. The callbacks receive a position and block-state snapshot. Return a status effect or `Optional.empty()`. A successful effect uses the declared durability and applies a cooldown to the item type. Costs are 0–64 durability and cooldowns are 1–1,200 ticks. Effects can last 1–12,000 ticks, with amplifiers 0–4.

## Irrigation Basin upgrades

Register an alternate ingredient for Mk II or Mk III. The player crouch-uses it on a placed basin. Progression remains sequential and the basin keeps its water. The count is consumed only after the upgrade succeeds, and Creative players keep their ingredients.

```java
AgriEvolutionApi.registerBasinUpgrade(ResourceLocation.parse("fieldwork:copper_binding"),
        new AgriEvolutionApi.BasinUpgrade(2, 2));
```

This adds two Copper Bindings as an alternative to the usual copper block. Resource Workshop processing can be extended through data-pack recipes of type `agri_evolution:resource_workshop`. See the recipes under `data/agri_evolution/recipe/resource_workshop` in the Agri Evolution JAR for the ingredient, count, output, tier and time fields.

A future scripting bridge can call these same registration methods during startup. For now, use the Java entry point in a mod initializer.
