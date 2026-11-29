package com.agrievolution.content;

import com.agrievolution.api.AgriEvolutionApi.Ability;
import com.agrievolution.api.AgriEvolutionApi.AbilityContext;
import com.agrievolution.api.AgriEvolutionApi.BasinUpgrade;
import com.agrievolution.api.AgriEvolutionApi.Equipment;
import com.agrievolution.api.AgriEvolutionApi.SurfaceAction;
import com.agrievolution.api.AgriEvolutionApi.SurfaceContext;
import com.agrievolution.api.AgriEvolutionApi.SurfaceRule;
import com.agrievolution.api.AgriEvolutionApi.Trigger;
import com.agrievolution.platform.ModInfo;
import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public final class DeveloperHooks {
    private record Surface(SurfaceAction action, ResourceLocation block) {}
    private record RegisteredSurface(ResourceLocation id, SurfaceRule rule) {}

    private static final Map<ResourceLocation, Equipment> EQUIPMENT = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, BasinUpgrade> BASIN_UPGRADES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, Ability> ABILITIES = new ConcurrentHashMap<>();
    private static final Map<Surface, RegisteredSurface> SURFACES = new ConcurrentHashMap<>();
    private static final Set<ResourceLocation> REPORTED_ERRORS = ConcurrentHashMap.newKeySet();

    private DeveloperHooks() {}

    public static void registerEquipment(ResourceLocation item, Equipment definition) {
        checkAbility(definition.useAbility(), Trigger.USE);
        checkAbility(definition.harvestAbility(), Trigger.HARVEST);
        register(EQUIPMENT, item, definition);
    }

    public static void registerBasinUpgrade(ResourceLocation item, BasinUpgrade definition) {
        register(BASIN_UPGRADES, item, definition);
    }

    public static void registerAbility(ResourceLocation id, Ability definition) {
        register(ABILITIES, id, definition);
    }

    public static synchronized void registerSurface(ResourceLocation id, SurfaceAction action, ResourceLocation block, SurfaceRule rule) {
        checkExtensionId(id);
        var key = new Surface(Objects.requireNonNull(action, "action"), Objects.requireNonNull(block, "block"));
        if (SURFACES.values().stream().anyMatch(entry -> entry.id().equals(id))) {
            throw new IllegalArgumentException("Duplicate Agri Evolution surface ID " + id);
        }
        if (SURFACES.putIfAbsent(key, new RegisteredSurface(id, Objects.requireNonNull(rule, "rule"))) != null) {
            throw new IllegalArgumentException("Agri Evolution already has a " + action + " rule for " + block);
        }
    }

    private static <T> void register(Map<ResourceLocation, T> definitions, ResourceLocation id, T definition) {
        checkExtensionId(id);
        if (definitions.putIfAbsent(id, definition) != null) {
            throw new IllegalArgumentException("Duplicate Agri Evolution API registration " + id);
        }
    }

    private static void checkExtensionId(ResourceLocation id) {
        Objects.requireNonNull(id, "id");
        if (id.getNamespace().equals("minecraft") || id.getNamespace().equals(ModInfo.ID)) {
            throw new IllegalArgumentException("Use your add-on namespace for " + id);
        }
    }

    private static void checkAbility(@Nullable ResourceLocation id, Trigger trigger) {
        if (id == null) return;
        var ability = ABILITIES.get(id);
        if (ability == null || ability.trigger() != trigger) {
            throw new IllegalArgumentException("Register the " + trigger + " ability " + id + " before equipment that uses it");
        }
    }

    public static @Nullable Equipment equipment(ResourceLocation item) { return EQUIPMENT.get(item); }

    static @Nullable BasinUpgrade basinUpgrade(ItemStack stack) {
        return BASIN_UPGRADES.isEmpty() || stack.isEmpty() ? null : BASIN_UPGRADES.get(itemId(stack));
    }

    public static InteractionResult useEquipment(UseOnContext context) {
        if (EQUIPMENT.isEmpty() || context.getItemInHand().isEmpty()) return InteractionResult.PASS;
        var held = context.getItemInHand();
        var equipment = equipment(itemId(held));
        if (equipment == null) return InteractionResult.PASS;
        if (equipment.surface() != null) {
            var result = useSurface(equipment.surface(), context);
            if (result != InteractionResult.PASS) return result;
        }
        if (equipment.useAbility() == null || context.getPlayer() == null) return InteractionResult.PASS;
        var level = context.getLevel();
        var pos = context.getClickedPos();
        var player = context.getPlayer();
        var before = held.copy();
        if (!validUse(level, player, context.getHand(), held, before, pos, context.getClickedFace())) return InteractionResult.FAIL;
        var state = level.getBlockState(pos);
        if (level.isClientSide) return InteractionResult.SUCCESS;
        return runAbility(equipment.useAbility(), Trigger.USE, player, context.getHand(), held, before, pos, state)
                ? InteractionResult.CONSUME : InteractionResult.PASS;
    }

    static InteractionResult useSurface(SurfaceAction action, UseOnContext context) {
        if (SURFACES.isEmpty()) return InteractionResult.PASS;
        var level = context.getLevel();
        var pos = context.getClickedPos().immutable();
        if (!level.hasChunkAt(pos) || level.isOutsideBuildHeight(pos)) return InteractionResult.PASS;
        var state = level.getBlockState(pos);
        if (state.isAir() || state.hasBlockEntity()) return InteractionResult.PASS;
        var entry = SURFACES.get(new Surface(action, BuiltInRegistries.BLOCK.getKey(state.getBlock())));
        if (entry == null) return InteractionResult.PASS;
        var face = context.getClickedFace();
        boolean emptyAbove = level.isEmptyBlock(pos.above());
        if (action == SurfaceAction.TILL && (face == Direction.DOWN || !emptyAbove)) return InteractionResult.PASS;
        var player = context.getPlayer();
        var held = context.getItemInHand();
        var before = held.copy();
        var hand = context.getHand();
        if (!validUse(level, player, hand, held, before, pos, face) || state != level.getBlockState(pos)) {
            return InteractionResult.FAIL;
        }
        if (level.isClientSide) return InteractionResult.SUCCESS;
        boolean sneaking = player.isShiftKeyDown();
        try {
            var replacement = entry.rule().evaluate(new SurfaceContext(state, face, emptyAbove, sneaking)).orElse(null);
            if (replacement == null || replacement == state) return InteractionResult.PASS;
            if (replacement.isAir() || replacement.hasBlockEntity() || !replacement.canSurvive(level, pos)
                    || action == SurfaceAction.ADJUST && replacement.getBlock() != state.getBlock()
                    || !validUse(level, player, hand, held, before, pos, face)
                    || state != level.getBlockState(pos) || level.getBlockEntity(pos) != null
                    || sneaking != player.isShiftKeyDown() || emptyAbove != level.isEmptyBlock(pos.above())
                    || !level.setBlock(pos, replacement, Block.UPDATE_ALL)) return InteractionResult.FAIL;
            finishUse(player, hand, held, before, 1, 10);
            return InteractionResult.CONSUME;
        } catch (RuntimeException failure) {
            report(entry.id(), failure);
            return InteractionResult.FAIL;
        }
    }

    static void harvested(Player player, BlockPos pos, BlockState state, ItemStack used, ItemStack held) {
        if (EQUIPMENT.isEmpty() || used.isEmpty() || !held.is(used.getItem()) || player.getMainHandItem() != held
                || !(player instanceof ServerPlayer server) || server.gameMode.getGameModeForPlayer() != GameType.SURVIVAL) return;
        var equipment = equipment(itemId(held));
        if (equipment != null && equipment.harvestAbility() != null) {
            runAbility(equipment.harvestAbility(), Trigger.HARVEST, player, InteractionHand.MAIN_HAND, held, held.copy(), pos, state);
        }
    }

    private static boolean runAbility(ResourceLocation id, Trigger trigger, Player player, InteractionHand hand,
                                      ItemStack held, ItemStack before, BlockPos pos, BlockState state) {
        var ability = ABILITIES.get(id);
        var level = player.level();
        if (ability.durability() > held.getMaxDamage() - held.getDamageValue() || player.getCooldowns().isOnCooldown(held.getItem())
                || !WorkstationAccess.mayCompleteItemUse(level, player, hand, held, before)) return false;
        try {
            var effect = ability.handler().evaluate(new AbilityContext(trigger, itemId(held), level.dimension().location(),
                    pos.immutable(), state, player.isShiftKeyDown())).orElse(null);
            if (effect == null) return false;
            var type = BuiltInRegistries.MOB_EFFECT.getHolder(effect.id())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown status effect " + effect.id()));
            if (!WorkstationAccess.mayCompleteItemUse(level, player, hand, held, before)
                    || !player.addEffect(new MobEffectInstance(type, effect.durationTicks(), effect.amplifier()))) return false;
            finishUse(player, hand, held, before, ability.durability(), ability.cooldownTicks());
            return true;
        } catch (RuntimeException failure) {
            report(id, failure);
            return false;
        }
    }

    private static boolean validUse(Level level, @Nullable Player player, InteractionHand hand, ItemStack held,
                                    ItemStack before, BlockPos pos, Direction face) {
        return WorkstationAccess.mayCompleteItemUse(level, player, hand, held, before)
                && player.canInteractWithBlock(pos, 0.0) && !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
                && !player.getCooldowns().isOnCooldown(held.getItem())
                && WorkstationAccess.mayUse(level, pos, player, face, held)
                && WorkstationAccess.mayCompleteItemUse(level, player, hand, held, before);
    }

    private static void finishUse(Player player, InteractionHand hand, ItemStack held, ItemStack before, int wear, int cooldown) {
        if (!WorkstationAccess.mayCompleteItemUse(player.level(), player, hand, held, before)) return;
        player.getCooldowns().addCooldown(held.getItem(), cooldown);
        if (wear > 0 && held.isDamageableItem()) {
            held.hurtAndBreak(wear, player, hand == InteractionHand.MAIN_HAND ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND);
        }
    }

    private static ResourceLocation itemId(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()); }

    private static void report(ResourceLocation id, RuntimeException failure) {
        if (REPORTED_ERRORS.add(id)) LogUtils.getLogger().warn("Agri Evolution add-on hook {} failed", id, failure);
    }
}
