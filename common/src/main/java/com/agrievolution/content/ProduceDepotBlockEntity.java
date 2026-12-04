package com.agrievolution.content;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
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
    private NonNullList<ItemStack> stock = NonNullList.withSize(SIZE, ItemStack.EMPTY);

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
    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, stock, registries);
    }
    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        stock = NonNullList.withSize(SIZE, ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag, stock, registries);
    }
}
