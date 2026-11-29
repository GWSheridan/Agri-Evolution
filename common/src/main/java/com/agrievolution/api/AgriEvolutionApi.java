package com.agrievolution.api;

import com.agrievolution.content.DeveloperHooks;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Loader-independent entry point for Agri Evolution add-ons. Register definitions during mod startup. */
public final class AgriEvolutionApi {
    public static final int VERSION = 1;

    private AgriEvolutionApi() {}

    public static void registerEquipment(ResourceLocation item, Equipment equipment) {
        DeveloperHooks.registerEquipment(item, equipment);
    }

    public static void registerBasinUpgrade(ResourceLocation item, BasinUpgrade upgrade) {
        DeveloperHooks.registerBasinUpgrade(item, upgrade);
    }

    public static void registerAbility(ResourceLocation id, Ability ability) {
        DeveloperHooks.registerAbility(id, ability);
    }

    public static void registerSurface(ResourceLocation id, SurfaceAction action, ResourceLocation block, SurfaceRule rule) {
        DeveloperHooks.registerSurface(id, action, block, rule);
    }

    public static Optional<Equipment> equipment(ResourceLocation item) {
        return Optional.ofNullable(DeveloperHooks.equipment(item));
    }

    /** Call from a registered item's useOn override. A surface rule takes precedence over its use ability. */
    public static InteractionResult useEquipment(UseOnContext context) {
        return DeveloperHooks.useEquipment(context);
    }

    public enum SurfaceAction { TILL, RAKE, ADJUST }
    public enum Trigger { USE, HARVEST }

    public record Equipment(@Nullable SurfaceAction surface, @Nullable ResourceLocation useAbility,
                            @Nullable ResourceLocation harvestAbility) {
        public Equipment {
            if (surface == null && useAbility == null && harvestAbility == null) {
                throw new IllegalArgumentException("Equipment needs a surface action or an ability");
            }
        }
    }

    /** Tier is the displayed Mk number, either 2 or 3. */
    public record BasinUpgrade(int tier, int count) {
        public BasinUpgrade {
            if (tier < 2 || tier > 3 || count < 1 || count > 64) {
                throw new IllegalArgumentException("Basin upgrades require tier 2 or 3 and a count of 1 to 64");
            }
        }
    }

    public record Ability(Trigger trigger, int durability, int cooldownTicks, AbilityHandler handler) {
        public Ability {
            Objects.requireNonNull(trigger, "trigger");
            Objects.requireNonNull(handler, "handler");
            if (durability < 0 || durability > 64 || cooldownTicks < 1 || cooldownTicks > 1200) {
                throw new IllegalArgumentException("Invalid ability durability or cooldown");
            }
        }
    }

    @FunctionalInterface
    public interface AbilityHandler {
        Optional<Effect> evaluate(AbilityContext context);
    }

    public record AbilityContext(Trigger trigger, ResourceLocation equipment, ResourceLocation dimension,
                                 BlockPos pos, BlockState state, boolean sneaking) {}

    public record Effect(ResourceLocation id, int durationTicks, int amplifier) {
        public Effect {
            Objects.requireNonNull(id, "id");
            if (durationTicks < 1 || durationTicks > 12000 || amplifier < 0 || amplifier > 4) {
                throw new IllegalArgumentException("Invalid effect duration or amplifier");
            }
        }
    }

    @FunctionalInterface
    public interface SurfaceRule {
        /** Return the proposed replacement at the clicked position, or empty to leave it alone. */
        Optional<BlockState> evaluate(SurfaceContext context);
    }

    public record SurfaceContext(BlockState state, Direction face, boolean emptyAbove, boolean sneaking) {}
}
