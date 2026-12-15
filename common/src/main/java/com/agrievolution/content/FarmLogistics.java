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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

final class FarmLogistics {
    record Route(UUID field, ResourceLocation product, boolean enabled, boolean stockLimit, BlockPos outputDepot) {}

    enum StockCheck {
        READY(""), TARGET_REACHED("Stock target reached."), NEED_TARGET("Set a stock target for this product."),
        INCOMPLETE("Waiting for a complete stock count."), OWNER_AWAY("Waiting for the field owner nearby.");

        final String message;
        StockCheck(String message) { this.message = message; }
    }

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
        if (workshop && product == null) return null;
        boolean enabled = !saved.contains("Enabled", Tag.TAG_BYTE) || saved.getBoolean("Enabled");
        var depot = saved.contains("OutputDepot", Tag.TAG_LONG) ? BlockPos.of(saved.getLong("OutputDepot")) : null;
        return new Route(saved.getUUID("Field"), product, enabled, saved.getBoolean("StockLimit"), depot);
    }

    static void save(CompoundTag tag, Route route) {
        if (route == null) return;
        var saved = new CompoundTag();
        saved.putUUID("Field", route.field());
        if (route.product() != null) saved.putString("Product", route.product().toString());
        saved.putBoolean("Enabled", route.enabled());
        saved.putBoolean("StockLimit", route.stockLimit());
        if (route.outputDepot() != null) saved.putLong("OutputDepot", route.outputDepot().asLong());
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

    static String configure(ServerPlayer player, FarmLedgerData.Field field, CompoundTag input, String action) {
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
        if (action.equals("reserve")) {
            int amount = input.getInt("Amount");
            if (!(station instanceof ProduceDepotBlockEntity depot) || item == null || !input.contains("Amount", Tag.TAG_INT)
                    || amount > 0 && (!BuiltInRegistries.ITEM.containsKey(item) || BuiltInRegistries.ITEM.get(item) == Items.AIR)
                    || !depot.setReserve(item, amount)) {
                return "Choose a depot, an item and 0–4096 items. Each depot holds up to eight reserves.";
            }
            data.changed(field);
            return amount == 0 ? "Stock reserve cleared." : "Stock reserve saved.";
        }
        if (!(station instanceof ResourceWorkshopBlockEntity || station instanceof BatchCookingBlockEntity)) {
            return "Choose a Workshop or Batch Cooking Station.";
        }
        var old = route(station);
        boolean sameField = old != null && old.field().equals(field.id);
        if (active(level, station, old) && old.enabled() && !sameField) return "Another field is supplying this machine.";
        if (action.equals("route")) {
            if (!sameField || !input.contains("Limit", Tag.TAG_BYTE)
                    || input.contains("Depot") && !input.contains("Depot", Tag.TAG_LONG)) return "Enable automatic supply before setting a route.";
            var output = input.contains("Depot", Tag.TAG_LONG) ? BlockPos.of(input.getLong("Depot")) : null;
            if (output != null && (!(FarmProduction.linkedMachine(player, field, field.machines.indexOf(output)) instanceof ProduceDepotBlockEntity depot)
                    || !WorkstationAccess.mayUse(level, output, player, Direction.UP, ledger) || !WorkstationAccess.isCurrent(depot))) {
                return "Choose an available Produce Depot linked to this field.";
            }
            if (route(station) != old || !data.current(field, player.getUUID(), revision, true)
                    || !WorkstationAccess.mayCompleteItemUse(level, player, hand, ledger, before)
                    || !FarmLedgerService.nearby(player, field) || !FarmProduction.reachable(player, pos)
                    || output != null && !FarmProduction.reachable(player, output) || !WorkstationAccess.isCurrent(station)) {
                return "The machine or field links changed. Open its settings again.";
            }
            data.changed(field);
            setRoute(station, new Route(field.id, old.product(), old.enabled(), input.getBoolean("Limit"), output));
            return "Production settings saved.";
        }
        if (!input.contains("Enabled", Tag.TAG_BYTE)) return "Choose an automatic supply setting for this machine.";
        boolean enabled = input.getBoolean("Enabled");
        if (enabled && station instanceof ResourceWorkshopBlockEntity && (item == null || !field.targets.containsKey(item)
                || FarmProduction.workshopRecipes(level, item).isEmpty())) return "Select a saved Workshop target first.";
        if (!enabled && !sameField) return "Automatic supply is already off.";
        var product = station instanceof ResourceWorkshopBlockEntity ? enabled ? item : old.product() : null;
        data.changed(field);
        setRoute(station, new Route(field.id, product, enabled, sameField && old.stockLimit(), sameField ? old.outputDepot() : null));
        return enabled ? "Automatic supply enabled." : "Automatic supply paused.";
    }

    static StockCheck maintain(ServerLevel level, BaseContainerBlockEntity station, Route route, ResourceLocation product) {
        if (route == null || !route.enabled() || !active(level, station, route) || !WorkstationAccess.isCurrent(station)) return StockCheck.READY;
        var field = FarmLedgerData.get(level).fields.get(route.field());
        var owner = level.getServer().getPlayerList().getPlayer(field.owner);
        if (owner == null || !FarmLedgerService.nearby(owner, field) || !FarmProduction.reachable(owner, station.getBlockPos())) {
            return route.stockLimit() ? StockCheck.OWNER_AWAY : StockCheck.READY;
        }
        int revision = field.revision;
        var ledger = new ItemStack(AEItems.FARM_LEDGER.get());
        if (!WorkstationAccess.mayUse(level, station.getBlockPos(), owner, Direction.UP, ledger)
                || !stillCurrent(level, owner, field, revision, station, route)) return route.stockLimit() ? StockCheck.INCOMPLETE : StockCheck.READY;
        var output = route.outputDepot();
        if (output != null && FarmProduction.linkedMachine(owner, field, field.machines.indexOf(output)) instanceof ProduceDepotBlockEntity depot
                && WorkstationAccess.mayUse(level, output, owner, Direction.UP, ledger)) {
            FarmSupplies.deliver(station, depot, () -> FarmProduction.reachable(owner, output)
                    && stillCurrent(level, owner, field, revision, station, route));
        }
        if (product == null) return StockCheck.READY;
        var check = route.stockLimit() ? stockCheck(field.targets.get(product), FarmProduction.stock(owner, field, product)) : StockCheck.READY;
        if (!stillCurrent(level, owner, field, revision, station, route)) return route.stockLimit() ? StockCheck.INCOMPLETE : StockCheck.READY;
        if (check == StockCheck.READY) FarmSupplies.automatic(owner, field, station, product, route);
        return check;
    }

    static StockCheck stockCheck(Integer target, int count) {
        if (target == null) return StockCheck.NEED_TARGET;
        if (count < 0) return StockCheck.INCOMPLETE;
        return count >= target ? StockCheck.TARGET_REACHED : StockCheck.READY;
    }

    private static boolean stillCurrent(ServerLevel level, ServerPlayer owner, FarmLedgerData.Field field, int revision,
                                        BlockEntity station, Route route) {
        return owner.isAlive() && owner.mayBuild() && !owner.isSpectator() && FarmLedgerService.nearby(owner, field)
                && FarmProduction.reachable(owner, station.getBlockPos()) && WorkstationAccess.isCurrent(station)
                && FarmLedgerData.get(level).current(field, owner.getUUID(), revision, true) && route(station) == route;
    }

    static ResourceLocation queuedDish(BatchCookingBlockEntity kitchen) {
        var order = kitchen.order(0);
        return order == null ? null : BuiltInRegistries.ITEM.getKey(CookingFoods.ALL.get(order.dish()).item().get());
    }

    private FarmLogistics() {}
}
