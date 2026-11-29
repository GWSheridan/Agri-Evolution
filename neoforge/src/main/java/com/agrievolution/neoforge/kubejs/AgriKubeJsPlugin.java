package com.agrievolution.neoforge.kubejs;

import com.agrievolution.api.AgriEvolutionApi;
import com.agrievolution.api.AgriEvolutionApi.Ability;
import com.agrievolution.api.AgriEvolutionApi.BasinUpgrade;
import com.agrievolution.api.AgriEvolutionApi.Effect;
import com.agrievolution.api.AgriEvolutionApi.Equipment;
import com.agrievolution.api.AgriEvolutionApi.SurfaceAction;
import com.agrievolution.api.AgriEvolutionApi.Trigger;
import com.agrievolution.platform.ModInfo;
import dev.latvian.mods.kubejs.item.ItemBuilder;
import dev.latvian.mods.kubejs.plugin.KubeJSPlugin;
import dev.latvian.mods.kubejs.registry.BuilderTypeRegistry;
import dev.latvian.mods.kubejs.script.BindingRegistry;
import dev.latvian.mods.kubejs.script.ScriptType;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;

public final class AgriKubeJsPlugin implements KubeJSPlugin {
    @Override
    public void registerBindings(BindingRegistry bindings) {
        if (bindings.type() == ScriptType.STARTUP) {
            bindings.add("AgriEvolution", new Bindings());
        }
    }

    @Override
    public void registerBuilderTypes(BuilderTypeRegistry registry) {
        registry.of(Registries.ITEM, types -> types.add(ModInfo.id("farming_tool"), FarmingToolBuilder.class, FarmingToolBuilder::new));
    }

    public static final class FarmingToolBuilder extends ItemBuilder {
        public FarmingToolBuilder(ResourceLocation id) {
            super(id);
        }

        @Override
        public Item createObject() {
            return new Item(createItemProperties()) {
                @Override
                public InteractionResult useOn(UseOnContext context) {
                    var result = AgriEvolutionApi.useEquipment(context);
                    return result == InteractionResult.PASS ? super.useOn(context) : result;
                }
            };
        }
    }

    public static final class Bindings {
        public void registerTool(String item, @Nullable String action, @Nullable String useAbility, @Nullable String harvestAbility) {
            var surface = action == null ? null : surfaceAction(action);
            AgriEvolutionApi.registerEquipment(ResourceLocation.parse(item), new Equipment(surface,
                    useAbility == null ? null : ResourceLocation.parse(useAbility),
                    harvestAbility == null ? null : ResourceLocation.parse(harvestAbility)));
        }

        public void registerBasinUpgrade(String item, int tier, int count) {
            AgriEvolutionApi.registerBasinUpgrade(ResourceLocation.parse(item), new BasinUpgrade(tier, count));
        }

        public void registerAbility(String id, String trigger, String effect, int durationTicks, int amplifier,
                                    int durability, int cooldownTicks, boolean sneakingOnly) {
            var type = Trigger.valueOf(trigger.toUpperCase(Locale.ROOT));
            var result = new Effect(ResourceLocation.parse(effect), durationTicks, amplifier);
            AgriEvolutionApi.registerAbility(ResourceLocation.parse(id), new Ability(type, durability, cooldownTicks,
                    context -> sneakingOnly && !context.sneaking() ? Optional.empty() : Optional.of(result)));
        }

        public void registerSurface(String id, String action, String source, String target) {
            var type = surfaceAction(action);
            if (type == SurfaceAction.ADJUST) {
                throw new IllegalArgumentException("Use registerSpannerProperty for adjustments");
            }
            var targetId = ResourceLocation.parse(target);
            AgriEvolutionApi.registerSurface(ResourceLocation.parse(id), type, ResourceLocation.parse(source), context ->
                    Optional.of(BuiltInRegistries.BLOCK.getOptional(targetId)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown block " + targetId)).defaultBlockState()));
        }

        public void registerSpannerProperty(String id, String block, String property, String value) {
            AgriEvolutionApi.registerSurface(ResourceLocation.parse(id), SurfaceAction.ADJUST, ResourceLocation.parse(block), context -> {
                var state = context.state();
                var setting = state.getBlock().getStateDefinition().getProperty(property);
                if (setting == null) throw new IllegalArgumentException("Unknown property " + property + " on " + block);
                return Optional.of(setProperty(state, setting, value));
            });
        }

        private static <T extends Comparable<T>> BlockState setProperty(BlockState state, Property<T> property, String value) {
            return state.setValue(property, property.getValue(value)
                    .orElseThrow(() -> new IllegalArgumentException("Invalid value " + value + " for " + property.getName())));
        }

        private static SurfaceAction surfaceAction(String action) {
            return SurfaceAction.valueOf(action.toUpperCase(Locale.ROOT));
        }
    }
}
