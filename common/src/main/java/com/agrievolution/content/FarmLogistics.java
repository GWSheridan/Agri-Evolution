package com.agrievolution.content;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;

final class FarmLogistics {
    record Route(UUID field, ResourceLocation product) {}

    static Route route(BlockEntity station) {
        if (station instanceof ResourceWorkshopBlockEntity workshop) return workshop.autoSupply;
        if (station instanceof BatchCookingBlockEntity kitchen) return kitchen.autoSupply;
        return null;
    }

    private static void setRoute(BlockEntity station, Route route) {
        if (station instanceof ResourceWorkshopBlockEntity workshop) workshop.autoSupply = route;
        if (station instanceof BatchCookingBlockEntity kitchen) kitchen.autoSupply = route;
        station.setChanged();
    }

    static Route load(CompoundTag tag, boolean workshop) {
        var saved = tag.getCompound("LedgerSupply");
        if (!saved.hasUUID("Field") || saved.getUUID("Field").equals(FarmLedgerData.NONE)) return null;
        String id = saved.getString("Product");
        var product = workshop && !id.isEmpty() && FarmLedgerData.validSeedId(id) ? ResourceLocation.tryParse(id) : null;
        return workshop && product == null ? null : new Route(saved.getUUID("Field"), product);
    }

    static void save(CompoundTag tag, Route route) {
        if (route == null) return;
        var saved = new CompoundTag();
        saved.putUUID("Field", route.field());
        if (route.product() != null) saved.putString("Product", route.product().toString());
        tag.put("LedgerSupply", saved);
    }

    static void clearRoute(ServerLevel level, FarmLedgerData.Field field, BlockPos pos) {
        if (!field.dimension.equals(level.dimension().location().toString()) || !level.hasChunkAt(pos)) return;
        var station = level.getBlockEntity(pos);
        var route = route(station);
        if (route != null && route.field().equals(field.id)) setRoute(station, null);
    }

    static boolean active(ServerLevel level, BlockEntity station, Route route) {
        if (route == null) return false;
        var field = FarmLedgerData.get(level).fields.get(route.field());
        return field != null && field.dimension.equals(level.dimension().location().toString())
                && field.machines.contains(station.getBlockPos());
    }

    static String configure(ServerPlayer player, FarmLedgerData.Field field, CompoundTag input, boolean reserve) {
        if (!input.contains("Pos", Tag.TAG_LONG)) return "Choose a linked machine first.";
        if (!field.owner.equals(player.getUUID()) || !FarmLedgerService.nearby(player, field)) {
            return "Only the owner can change logistics settings near this field.";
        }
        var pos = BlockPos.of(input.getLong("Pos"));
        var level = player.serverLevel();
        int revision = field.revision;
        var station = FarmProduction.linkedMachine(player, field, field.machines.indexOf(pos));
        var hand = player.getMainHandItem().getItem() instanceof FarmLedgerItem ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        var ledger = player.getItemInHand(hand);
        var before = ledger.copy();
        var data = FarmLedgerData.get(level);
        if (station == null || !(ledger.getItem() instanceof FarmLedgerItem)
                || !WorkstationAccess.mayUse(level, pos, player, Direction.UP, ledger)
                || !WorkstationAccess.mayCompleteItemUse(level, player, hand, ledger, before)
                || !FarmLedgerService.nearby(player, field) || !FarmProduction.reachable(player, pos)
                || !WorkstationAccess.isCurrent(station) || !data.current(field, player.getUUID(), revision, true)) {
            return "That linked machine is unavailable or out of range.";
        }
        String id = input.getString("Item");
        var item = !id.isEmpty() && FarmLedgerData.validSeedId(id) ? ResourceLocation.tryParse(id) : null;
        if (reserve) {
            int amount = input.getInt("Amount");
            if (!(station instanceof ProduceDepotBlockEntity depot) || item == null || !input.contains("Amount", Tag.TAG_INT)
                    || amount > 0 && (!BuiltInRegistries.ITEM.containsKey(item) || BuiltInRegistries.ITEM.get(item) == Items.AIR)
                    || !depot.setReserve(item, amount)) {
                return "Choose a depot, an item and 0–4096 items. Each depot holds up to eight reserves.";
            }
            data.changed(field);
            return amount == 0 ? "Stock reserve cleared." : "Stock reserve saved.";
        }
        if (!(station instanceof ResourceWorkshopBlockEntity || station instanceof BatchCookingBlockEntity)
                || !input.contains("Enabled", Tag.TAG_BYTE)) return "Choose an automatic supply setting for this machine.";
        var old = route(station);
        if (active(level, station, old) && !old.field().equals(field.id)) return "Another field is supplying this machine.";
        boolean enabled = input.getBoolean("Enabled");
        if (enabled && station instanceof ResourceWorkshopBlockEntity && (item == null || !field.targets.containsKey(item)
                || FarmProduction.workshopRecipes(level, item).isEmpty())) return "Select a saved Workshop target first.";
        setRoute(station, enabled ? new Route(field.id, station instanceof ResourceWorkshopBlockEntity ? item : null) : null);
        data.changed(field);
        return enabled ? "Automatic supply enabled." : "Automatic supply paused.";
    }

    static void supply(ServerLevel level, BlockEntity station, Route route) {
        if (!active(level, station, route) || !WorkstationAccess.isCurrent(station)) return;
        var field = FarmLedgerData.get(level).fields.get(route.field());
        var owner = level.getServer().getPlayerList().getPlayer(field.owner);
        if (owner == null || !FarmLedgerService.nearby(owner, field)) return;
        var product = station instanceof BatchCookingBlockEntity kitchen ? queuedDish(kitchen) : route.product();
        if (product != null) FarmSupplies.automatic(owner, field, station, product, route);
    }

    static ResourceLocation queuedDish(BatchCookingBlockEntity kitchen) {
        var order = kitchen.order(0);
        return order == null ? null : BuiltInRegistries.ITEM.getKey(CookingFoods.ALL.get(order.dish()).item().get());
    }

    private FarmLogistics() {}
}
