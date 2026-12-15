package com.agrievolution.content;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

final class FarmSupplies {
    static String supply(ServerPlayer player, FarmLedgerData.Field field, BlockPos destination, ResourceLocation product) {
        return attempt(player, field, destination, product, null, null, true);
    }

    static String inspect(ServerPlayer player, FarmLedgerData.Field field, BlockPos destination, ResourceLocation product) {
        return attempt(player, field, destination, product, null, null, false);
    }

    static void automatic(ServerPlayer owner, FarmLedgerData.Field field, BlockEntity station, ResourceLocation product,
                          FarmLogistics.Route route) {
        if (!route.enabled()) return;
        attempt(owner, field, station.getBlockPos(), product, station, route, true);
    }

    static void deliver(BaseContainerBlockEntity station, ProduceDepotBlockEntity depot, BooleanSupplier allowed) {
        var output = FarmProduction.stockSlots(station);
        var sourceItems = station instanceof ResourceWorkshopBlockEntity workshop ? workshop.getItems()
                : ((BatchCookingBlockEntity) station).getItems();
        if (sourceItems.subList(output.start(), output.end()).stream().allMatch(ItemStack::isEmpty)) return;
        var source = new TransferInventory(station, sourceItems);
        var target = new TransferInventory(depot, depot.getItems());
        boolean moved = false;
        for (int slot = output.start(); slot < output.end(); slot++) {
            var stack = source.next.get(slot);
            if (stack.isEmpty()) continue;
            int remaining = stack.getCount();
            for (boolean empty : new boolean[] {false, true}) {
                for (int i = 0; i < target.next.size() && remaining > 0; i++) {
                    var there = target.next.get(i);
                    if (there.isEmpty() != empty || !empty && !ItemStack.isSameItemSameComponents(there, stack)) continue;
                    int amount = Math.min(remaining, outputCapacity(depot, there, stack));
                    if (amount > 0) {
                        target.next.set(i, stack.copyWithCount(there.getCount()+amount));
                        remaining -= amount;
                    }
                }
            }
            if (remaining == stack.getCount()) continue;
            source.next.set(slot, stack.copyWithCount(remaining));
            moved = true;
        }
        if (!moved || !allowed.getAsBoolean() || !source.current() || !target.current()) return;
        source.install();
        target.install();
        source.changed();
        target.changed();
    }

    static boolean outputBlocked(FarmProduction.StockSlots output, ProduceDepotBlockEntity depot) {
        for (int i = output.start(); i < output.end(); i++) {
            var stack = output.container().getItem(i);
            if (stack.isEmpty()) continue;
            if (depot.getItems().stream().noneMatch(there -> (there.isEmpty() || ItemStack.isSameItemSameComponents(there, stack))
                    && outputCapacity(depot, there, stack) > 0)) return true;
        }
        return false;
    }

    private static int outputCapacity(ProduceDepotBlockEntity depot, ItemStack there, ItemStack stack) {
        return Math.max(0, Math.min(depot.getMaxStackSize(), stack.getMaxStackSize()) - there.getCount());
    }

    private static String attempt(ServerPlayer player, FarmLedgerData.Field field, BlockPos destination, ResourceLocation product,
                                  BlockEntity expected, FarmLogistics.Route route, boolean install) {
        if (product == null || !field.canEdit(player.getUUID()) || !FarmLedgerService.nearby(player, field)
                || !player.isAlive() || !player.mayBuild() || player.isSpectator()) {
            return "Choose a linked job near an editable field.";
        }
        var level = player.serverLevel();
        var hand = player.getMainHandItem().getItem() instanceof FarmLedgerItem ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        var held = route == null ? player.getItemInHand(hand) : new ItemStack(AEItems.FARM_LEDGER.get());
        if (!(held.getItem() instanceof FarmLedgerItem)) return "Hold your Farm Ledger to supply a job.";
        var heldBefore = held.copy();
        int revision = field.revision;
        var station = FarmProduction.linkedMachine(player, field, field.machines.indexOf(destination));
        if (!(station instanceof ResourceWorkshopBlockEntity || station instanceof BatchCookingBlockEntity)
                || expected != null && station != expected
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
        var data = FarmLedgerData.get(level);
        if (!current(data, field, revision, player, station, route, hand, held, heldBefore)) {
            return "Farm links changed. Check the job again.";
        }

        TransferInventory target;
        Plan plan;
        if (station instanceof ResourceWorkshopBlockEntity workshop) {
            if (!field.targets.containsKey(product)) return "Select a saved Workshop target first.";
            target = new TransferInventory(workshop, workshop.getItems());
            plan = fillWorkshop(level, workshop, product, depots, target.next);
        } else {
            var kitchen = (BatchCookingBlockEntity) station;
            target = new TransferInventory(kitchen, kitchen.getItems());
            plan = fillKitchen(level, kitchen, product, depots, target.next);
        }
        if (plan.blocked() != null) return plan.blocked();
        if (plan.count() == 0) return "The next job already has its ingredients.";
        if (!install) return "Depots can supply " + plan.count() + " items for this job.";
        if (!target.current() || depots.stream().anyMatch(depot -> !depot.current() || !FarmProduction.reachable(player, depot.owner.getBlockPos()))
                || !current(data, field, revision, player, station, route, hand, held, heldBefore)) {
            return "Stock or farm access changed. Check the job again.";
        }
        // Install every slot change before notifying chunks or neighboring comparators.
        target.install();
        depots.forEach(TransferInventory::install);
        target.changed();
        depots.forEach(TransferInventory::changed);
        return "Supplied " + plan.count() + " items for the next job.";
    }

    private static boolean current(FarmLedgerData data, FarmLedgerData.Field field, int revision, ServerPlayer player,
                                   BlockEntity station, FarmLogistics.Route route, InteractionHand hand, ItemStack held, ItemStack before) {
        var level = player.serverLevel();
        if (!data.current(field, player.getUUID(), revision, route != null) || station.getLevel() != level
                || !FarmLedgerService.nearby(player, field) || !FarmProduction.reachable(player, station.getBlockPos())
                || !WorkstationAccess.isCurrent(station)) return false;
        return route == null ? WorkstationAccess.mayCompleteItemUse(level, player, hand, held, before)
                : player.isAlive() && player.mayBuild() && !player.isSpectator() && FarmLogistics.route(station) == route;
    }

    private record Plan(int count, String blocked) {
        static Plan blocked(String reason) { return new Plan(0, reason); }
    }

    private static Plan fillWorkshop(ServerLevel level, ResourceWorkshopBlockEntity workshop, ResourceLocation product,
                                    List<TransferInventory> depots, List<ItemStack> inputs) {
        var choice = FarmProduction.preferredWorkshopRecipe(workshop, FarmProduction.workshopRecipes(level, product));
        if (choice == null) return Plan.blocked("No Workshop recipe makes the selected item.");
        var recipe = choice.value();
        if (recipe.tier() > workshop.tier()) return Plan.blocked("Requires Workshop Mk " + recipe.tier() + ".");
        if (!recipe.fitsOutput(inputs.get(ResourceWorkshopBlockEntity.OUTPUT))) return Plan.blocked("Clear the Workshop output slot.");
        var material = fillSlot(depots, inputs, ResourceWorkshopBlockEntity.MATERIAL, recipe.material(), recipe.materialCount());
        if (material.blocked() != null) return material;
        var binder = fillSlot(depots, inputs, ResourceWorkshopBlockEntity.BINDER, recipe.binder(), recipe.binderCount());
        if (binder.blocked() != null) return binder;
        var selected = level.getRecipeManager().getRecipeFor(AERecipes.RESOURCE_WORKSHOP.get(),
                new ResourceWorkshopRecipe.Input(inputs.get(ResourceWorkshopBlockEntity.MATERIAL).copy(),
                        inputs.get(ResourceWorkshopBlockEntity.BINDER).copy()), level);
        return selected.filter(found -> found.value() == recipe).isPresent() ? new Plan(material.count()+binder.count(), null)
                : Plan.blocked("Those inputs match a different Workshop recipe.");
    }

    private static Plan fillSlot(List<TransferInventory> depots, List<ItemStack> inputs, int slot, Ingredient ingredient, int amount) {
        var stack = inputs.get(slot);
        if (!stack.isEmpty() && !ingredient.test(stack.copy())) {
            return Plan.blocked("Clear the Workshop " + (slot == ResourceWorkshopBlockEntity.MATERIAL ? "material" : "binder") + " slot.");
        }
        int missing = Math.max(0, amount - stack.getCount());
        for (int i = 0; i < missing; i++) {
            var taken = takeOne(depots, inputs, slot, slot+1, ingredient::test, () -> true);
            if (taken != Take.ADDED) return Plan.blocked(shortage(depots, taken, ingredient, missing-i));
        }
        return new Plan(missing, null);
    }

    private static Plan fillKitchen(ServerLevel level, BatchCookingBlockEntity kitchen, ResourceLocation product,
                                   List<TransferInventory> depots, List<ItemStack> inputs) {
        var order = kitchen.order(0);
        if (order == null) return Plan.blocked("Queue a meal at the Batch Cooking Station.");
        var dish = CookingFoods.ALL.get(order.dish());
        if (!product.equals(BuiltInRegistries.ITEM.getKey(dish.item().get()))) return Plan.blocked("The next queued meal changed.");
        var recipe = BatchCookingBlockEntity.recipe(level.getRecipeManager(), level.registryAccess(), dish);
        if (recipe == null) return Plan.blocked("The queued meal recipe is unavailable.");
        var missing = kitchen.missingIngredients(recipe, inputs);
        int count = missing.size();
        for (int step = 0; step < count && !missing.isEmpty(); step++) {
            int remaining = missing.size();
            // An extra alternative may free an ingredient already in the kitchen for a more specific slot.
            var taken = takeOne(depots, inputs, 0, BatchCookingBlockEntity.FOOD,
                    stack -> recipe.getIngredients().stream().anyMatch(ingredient -> ingredient.test(stack)),
                    () -> kitchen.missingIngredients(recipe, inputs).size() < remaining);
            if (taken != Take.ADDED) return Plan.blocked(shortage(depots, taken, missing.getFirst(), 1));
            missing = kitchen.missingIngredients(recipe, inputs);
        }
        if (!missing.isEmpty()) return Plan.blocked("The queued meal ingredients changed.");
        var status = kitchen.supplyStatus(level, recipe, dish, inputs);
        if (kitchen.order(0) != order || BatchCookingBlockEntity.recipe(level.getRecipeManager(), level.registryAccess(), dish) != recipe) {
            return Plan.blocked("The next queued meal changed.");
        }
        return switch (status) {
            case COOKING -> new Plan(count, null);
            case OUTPUT_FULL -> Plan.blocked("Clear the meal output slots.");
            case CONTAINERS_FULL -> Plan.blocked("Clear the cooking container returns.");
            default -> Plan.blocked("The queued meal recipe is unavailable.");
        };
    }

    private enum Take { ADDED, RESERVED, NO_SLOT, MISSING }

    private static Take takeOne(List<TransferInventory> depots, List<ItemStack> inputs, int start, int end,
                                Predicate<ItemStack> matches, BooleanSupplier improves) {
        boolean reserved = false;
        boolean noSlot = false;
        var rejected = ItemStackLinkedSet.createTypeAndComponentsSet();
        for (var depot : depots) {
            for (int source = 0; source < depot.next.size(); source++) {
                var stack = depot.next.get(source);
                if (stack.isEmpty() || rejected.contains(stack) || !matches.test(stack.copy())) continue;
                int destination = slotFor(inputs, start, end, stack);
                if (destination < 0) {
                    noSlot |= depot.available(stack);
                    continue;
                }
                var target = inputs.get(destination);
                inputs.set(destination, stack.copyWithCount(target.getCount()+1));
                if (improves.getAsBoolean()) {
                    if (depot.available(stack)) {
                        depot.take(source, stack);
                        return Take.ADDED;
                    }
                    reserved = true;
                } else {
                    rejected.add(stack.copy());
                }
                inputs.set(destination, target);
            }
        }
        return reserved ? Take.RESERVED : noSlot ? Take.NO_SLOT : Take.MISSING;
    }

    private static String shortage(List<TransferInventory> depots, Take result, Ingredient ingredient, int amount) {
        if (depots.isEmpty()) return "Link an available Produce Depot to supply this job.";
        if (result == Take.NO_SLOT) return "Make room in the machine's input slots.";
        var names = Arrays.stream(ingredient.getItems()).map(stack -> stack.getHoverName().getString()).distinct().limit(2).toList();
        String item = names.isEmpty() ? "recipe ingredient" : names.getFirst() + (names.size() > 1 ? " or an alternative" : "");
        return (result == Take.RESERVED ? "Stock reserved: " : "Depot shortage: ") + amount + " × " + item + ".";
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
        final Map<ResourceLocation, Integer> reserves;
        final Map<ResourceLocation, Integer> surplus = new HashMap<>();
        boolean modified;

        TransferInventory(BaseContainerBlockEntity owner, List<ItemStack> slots) {
            this.owner = owner;
            this.slots = slots;
            snapshot = new ContainerSnapshot(owner);
            next = new ArrayList<>(slots);
            reserves = owner instanceof ProduceDepotBlockEntity depot ? depot.reserves() : Map.of();
            if (reserves.isEmpty()) return;
            reserves.forEach((item, amount) -> surplus.put(item, -amount));
            for (var stack : slots) if (!stack.isEmpty()) surplus.computeIfPresent(itemId(stack), (key, count) -> count + stack.getCount());
        }

        boolean available(ItemStack stack) { return surplus.isEmpty() || surplus.getOrDefault(itemId(stack), 1) > 0; }
        void take(int source, ItemStack stack) {
            if (!surplus.isEmpty()) surplus.computeIfPresent(itemId(stack), (key, count) -> count - 1);
            next.set(source, stack.copyWithCount(stack.getCount()-1));
        }
        private static ResourceLocation itemId(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()); }
        boolean current() {
            return WorkstationAccess.isCurrent(owner) && snapshot.current()
                    && (!(owner instanceof ProduceDepotBlockEntity depot) || reserves.equals(depot.reserves()));
        }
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
