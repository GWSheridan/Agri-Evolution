package com.agrievolution.content;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public final class ProduceDepotBlockEntity extends BaseContainerBlockEntity {
    public static final int SIZE = 54;
    public static final int MAX_RESERVES = 8, MAX_RESERVE = 4096;
    private NonNullList<ItemStack> stock = NonNullList.withSize(SIZE, ItemStack.EMPTY);
    private final Map<ResourceLocation, Integer> reserves = new LinkedHashMap<>();

    public ProduceDepotBlockEntity(BlockPos pos, BlockState state) {
        super(AEBlockEntities.PRODUCE_DEPOT.get(), pos, state);
    }

    @Override public int getContainerSize() { return SIZE; }
    @Override protected NonNullList<ItemStack> getItems() { return stock; }
    @Override protected void setItems(NonNullList<ItemStack> items) { stock = items; }
    @Override protected Component getDefaultName() { return Component.translatable("block.agri_evolution.produce_depot"); }
    @Override protected AbstractContainerMenu createMenu(int id, Inventory inventory) {
        return ChestMenu.sixRows(id, inventory, this);
    }
    @Override public boolean stillValid(Player player) {
        return player != null && player.isAlive() && !player.isSpectator()
                && WorkstationAccess.stillValid(this, player) && super.stillValid(player);
    }
    boolean setReserve(ResourceLocation item, int amount) {
        if (item == null || item.toString().length() > 128 || amount < 0 || amount > MAX_RESERVE) return false;
        if (amount == 0) {
            if (reserves.remove(item) != null) setChanged();
        } else {
            if (reserves.size() >= MAX_RESERVES && !reserves.containsKey(item)) return false;
            if (!Integer.valueOf(amount).equals(reserves.put(item, amount))) setChanged();
        }
        return true;
    }
    Map<ResourceLocation, Integer> reserves() { return Map.copyOf(reserves); }
    CompoundTag saveReserves() {
        var saved = new CompoundTag();
        reserves.forEach((item, amount) -> saved.putInt(item.toString(), amount));
        return saved;
    }
    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, stock, registries);
        if (!reserves.isEmpty()) tag.put("LedgerReserves", saveReserves());
    }
    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        stock = NonNullList.withSize(SIZE, ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag, stock, registries);
        reserves.clear();
        var saved = tag.getCompound("LedgerReserves");
        for (var key : saved.getAllKeys()) {
            if (reserves.size() == MAX_RESERVES) break;
            if (key.isEmpty() || key.length() > 128 || !saved.contains(key, Tag.TAG_INT)) continue;
            var item = ResourceLocation.tryParse(key);
            int amount = saved.getInt(key);
            if (item != null && amount > 0 && amount <= MAX_RESERVE) reserves.putIfAbsent(item, amount);
        }
    }
}
