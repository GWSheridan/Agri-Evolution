package com.agrievolution.content;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;

final class FarmSupplies {
    static String supply(ServerPlayer player, FarmLedgerData.Field field, BlockPos destination, ResourceLocation product) {
        if (product == null || !field.canEdit(player.getUUID()) || !FarmLedgerService.nearby(player, field)) {
            return "Choose a linked job near an editable field.";
        }
        var level = player.serverLevel();
        var ledger = player.getMainHandItem().getItem() instanceof FarmLedgerItem ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        var held = player.getItemInHand(ledger);
        if (!(held.getItem() instanceof FarmLedgerItem)) return "Hold your Farm Ledger to supply a job.";
        var heldBefore = held.copy();
        int revision = field.revision;
        var station = FarmProduction.linkedMachine(player, field, field.machines.indexOf(destination));
        if (!(station instanceof ResourceWorkshopBlockEntity || station instanceof BatchCookingBlockEntity)
                || !WorkstationAccess.mayUse(level, destination, player, Direction.UP, held)) {
            return "That linked machine is out of reach or unavailable.";
        }
        var depots = new ArrayList<TransferInventory>();
        for (int i = 0; i < field.machines.size(); i++) {
            if (field.machineTypes.size() <= i || !field.machineTypes.get(i).equals("agri_evolution:produce_depot")) continue;
            if (FarmProduction.linkedMachine(player, field, i) instanceof ProduceDepotBlockEntity depot
                    && WorkstationAccess.mayUse(level, depot.getBlockPos(), player, Direction.UP, held)) {
                depots.add(new TransferInventory(depot, depot.getItems()));
            }
        }
        if (depots.isEmpty()) return "Link a nearby Produce Depot to supply this job.";
        var data = FarmLedgerData.get(level);
        if (!data.current(field, player.getUUID(), revision, false)
                || !WorkstationAccess.mayCompleteItemUse(level, player, ledger, held, heldBefore)
                || !WorkstationAccess.isCurrent(station)) return "Farm links changed. Check the job again.";

        TransferInventory target;
        int count;
        if (station instanceof ResourceWorkshopBlockEntity workshop) {
            if (!field.targets.containsKey(product)) return "Select a saved Workshop target first.";
            target = new TransferInventory(workshop, workshop.getItems());
            count = fillWorkshop(level, workshop, product, depots, target.next);
        } else {
            var kitchen = (BatchCookingBlockEntity) station;
            target = new TransferInventory(kitchen, kitchen.getItems());
            count = fillKitchen(level, kitchen, product, depots, target.next);
        }
        if (count < 0) return "The job changed, is blocked, or needs more supplies or space.";
        if (count == 0) return "The next job already has its ingredients.";
        if (!target.current() || depots.stream().anyMatch(depot -> !depot.current())
                || !data.current(field, player.getUUID(), revision, false)
                || !WorkstationAccess.mayCompleteItemUse(level, player, ledger, held, heldBefore)) {
            return "Stock or farm access changed. Check the job again.";
        }
        // Install every slot change before notifying chunks or neighboring comparators.
        target.install();
        depots.forEach(TransferInventory::install);
        target.changed();
        depots.forEach(TransferInventory::changed);
        return "Supplied " + count + " items for the next job.";
    }

    private static int fillWorkshop(ServerLevel level, ResourceWorkshopBlockEntity workshop, ResourceLocation product,
                                    List<TransferInventory> depots, List<ItemStack> inputs) {
        var choice = FarmProduction.preferredWorkshopRecipe(workshop, FarmProduction.workshopRecipes(level, product));
        if (choice == null) return -1;
        var recipe = choice.value();
        if (recipe.tier() > workshop.tier() || !recipe.fitsOutput(inputs.get(ResourceWorkshopBlockEntity.OUTPUT))) return -1;
        int material = fillSlot(depots, inputs, ResourceWorkshopBlockEntity.MATERIAL, recipe.material(), recipe.materialCount());
        if (material < 0) return -1;
        int binder = fillSlot(depots, inputs, ResourceWorkshopBlockEntity.BINDER, recipe.binder(), recipe.binderCount());
        if (binder < 0) return -1;
        var selected = level.getRecipeManager().getRecipeFor(AERecipes.RESOURCE_WORKSHOP.get(),
                new ResourceWorkshopRecipe.Input(inputs.get(ResourceWorkshopBlockEntity.MATERIAL).copy(),
                        inputs.get(ResourceWorkshopBlockEntity.BINDER).copy()), level);
        return selected.filter(found -> found.id().equals(choice.id())).isPresent() ? material+binder : -1;
    }

    private static int fillSlot(List<TransferInventory> depots, List<ItemStack> inputs, int slot, Ingredient ingredient, int amount) {
        var stack = inputs.get(slot);
        if (!stack.isEmpty() && !ingredient.test(stack.copy())) return -1;
        int missing = Math.max(0, amount - stack.getCount());
        for (int i = 0; i < missing; i++) {
            if (!takeOne(depots, inputs, slot, slot+1, ingredient)) return -1;
        }
        return missing;
    }

    private static int fillKitchen(ServerLevel level, BatchCookingBlockEntity kitchen, ResourceLocation product,
                                   List<TransferInventory> depots, List<ItemStack> inputs) {
        var order = kitchen.order(0);
        if (order == null) return -1;
        var dish = CookingFoods.ALL.get(order.dish());
        if (!product.getNamespace().equals("agri_evolution") || !product.getPath().equals(dish.id())) return -1;
        var recipe = BatchCookingBlockEntity.recipe(level.getRecipeManager(), level.registryAccess(), dish);
        if (recipe == null) return -1;
        var missing = kitchen.missingIngredients(recipe, inputs);
        int count = missing.size();
        for (int i = 0; i < count; i++) {
            if (missing.isEmpty() || !takeOne(depots, inputs, 0, BatchCookingBlockEntity.FOOD, missing.getFirst())) return -1;
            missing = kitchen.missingIngredients(recipe, inputs);
        }
        return missing.isEmpty() && kitchen.order(0) == order
                && BatchCookingBlockEntity.recipe(level.getRecipeManager(), level.registryAccess(), dish) == recipe ? count : -1;
    }

    private static boolean takeOne(List<TransferInventory> depots, List<ItemStack> inputs, int start, int end, Ingredient ingredient) {
        for (var depot : depots) {
            for (int source = 0; source < depot.next.size(); source++) {
                var stack = depot.next.get(source);
                if (stack.isEmpty() || !ingredient.test(stack.copy())) continue;
                int destination = slotFor(inputs, start, end, stack);
                if (destination < 0) continue;
                var target = inputs.get(destination);
                inputs.set(destination, stack.copyWithCount(target.getCount()+1));
                depot.next.set(source, stack.copyWithCount(stack.getCount()-1));
                return true;
            }
        }
        return false;
    }

    private static int slotFor(List<ItemStack> inputs, int start, int end, ItemStack input) {
        int empty = -1;
        for (int slot = start; slot < end; slot++) {
            var stack = inputs.get(slot);
            if (stack.isEmpty() && empty < 0) empty = slot;
            else if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, input) && stack.getCount() < stack.getMaxStackSize()) return slot;
        }
        return empty;
    }

    private static final class TransferInventory {
        final BaseContainerBlockEntity owner;
        final ContainerSnapshot snapshot;
        final List<ItemStack> slots;
        final List<ItemStack> next;
        boolean modified;

        TransferInventory(BaseContainerBlockEntity owner, List<ItemStack> slots) {
            this.owner = owner;
            this.slots = slots;
            snapshot = new ContainerSnapshot(owner);
            next = new ArrayList<>(slots);
        }

        boolean current() { return WorkstationAccess.isCurrent(owner) && snapshot.current(); }
        void install() {
            for (int i = 0; i < slots.size(); i++) {
                if (slots.get(i) != next.get(i)) {
                    slots.set(i, next.get(i));
                    modified = true;
                }
            }
        }
        void changed() { if (modified) owner.setChanged(); }
    }

    private FarmSupplies() {}
}
