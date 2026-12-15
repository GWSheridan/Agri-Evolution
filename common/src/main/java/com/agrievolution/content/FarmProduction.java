package com.agrievolution.content;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.entity.BlockEntity;

final class FarmProduction {
    private static final int OPTION_LIMIT = 8;
    private record Choices(List<String> items, boolean more) {}

    static CompoundTag survey(ServerPlayer player, FarmLedgerData.Field field, ResourceLocation focusedItem) {
        return survey(player, field, focusedItem, null);
    }

    static CompoundTag survey(ServerPlayer player, FarmLedgerData.Field field, ResourceLocation focusedItem, BlockPos focusStation) {
        var result = new CompoundTag();
        if (!field.canView(player.getUUID()) || !FarmLedgerService.nearby(player, field)) return result;
        var level = player.serverLevel();
        var inventory = new HashMap<String, Integer>();
        var stations = new ListTag();
        int known = 0, linked = 0;
        var workshopRecipes = workshopRecipes(level, focusedItem);
        var depots = new ListTag();
        for (int i = 0; i < field.machines.size(); i++) {
            if (i >= field.machineTypes.size() || !produces(field.machineTypes.get(i))) continue;
            linked++;
            var entity = linkedMachine(player, field, i);
            if (entity == null) continue;
            known++;
            var station = new CompoundTag();
            station.putLong("Pos", entity.getBlockPos().asLong());
            if (entity instanceof ResourceWorkshopBlockEntity workshop) {
                count(inventory, workshop, ResourceWorkshopBlockEntity.OUTPUT, ResourceWorkshopBlockEntity.SLOTS);
                workshopRequests(workshop, workshopRecipes, station);
                stations.add(station);
            } else if (entity instanceof BatchCookingBlockEntity kitchen) {
                count(inventory, kitchen, BatchCookingBlockEntity.FOOD, BatchCookingBlockEntity.RETURNS);
                kitchenRequests(level, kitchen, focusedItem, station);
                stations.add(station);
            } else if (entity instanceof VerticalGreenhouseBlockEntity greenhouse) {
                count(inventory, greenhouse, VerticalGreenhouseBlockEntity.HARVEST, VerticalGreenhouseBlockEntity.OFFSPRING);
            } else if (entity instanceof BotanicalGreenhouseBlockEntity greenhouse) {
                count(inventory, greenhouse, 0, BotanicalGreenhouseBlockEntity.STORAGE_SIZE);
            } else if (entity instanceof ProduceDepotBlockEntity depot) {
                count(inventory, depot, 0, ProduceDepotBlockEntity.SIZE);
                station.put("Reserves", depot.saveReserves());
                depots.add(station);
            }
        }
        var stock = new CompoundTag();
        field.targets.keySet().forEach(item -> stock.putInt(item.toString(), inventory.getOrDefault(item.toString(), 0)));
        CompoundTag inspected = null;
        for (var entry : stations) {
            var station = (CompoundTag) entry;
            var pos = BlockPos.of(station.getLong("Pos"));
            var block = level.hasChunkAt(pos) ? level.getBlockEntity(pos) : null;
            var route = FarmLogistics.route(block);
            if (block != null && FarmLogistics.active(level, block, route)) {
                boolean ownRoute = route.field().equals(field.id);
                station.putBoolean("Auto", ownRoute);
                station.putBoolean("AutoElsewhere", !ownRoute);
                if (ownRoute && route.product() != null) station.putString("AutoTarget", route.product().toString());
            }
            if (inspected == null || pos.equals(focusStation)) inspected = station;
            for (var tag : station.getList("Needs", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                var request = (CompoundTag) tag;
                var options = request.getList("Options", net.minecraft.nbt.Tag.TAG_STRING);
                int available = 0;
                for (int option = 0; option < options.size(); option++) {
                    available += inventory.getOrDefault(options.getString(option), 0);
                }
                request.putInt("Stock", available);
            }
        }
        if (inspected != null && field.canEdit(player.getUUID())) {
            boolean autoTarget = inspected.contains("AutoTarget");
            String item = inspected.getString(autoTarget ? "AutoTarget" : "Result");
            if (!item.isEmpty()) {
                inspected.putString("SupplyStatus", FarmSupplies.inspect(player, field, BlockPos.of(inspected.getLong("Pos")), ResourceLocation.parse(item)));
            }
        }
        result.putBoolean("Nearby", true);
        result.putInt("Linked", linked);
        result.putInt("Known", known);
        result.putInt("Depots", depots.size());
        result.put("DepotList", depots);
        result.put("Stock", stock);
        result.put("Stations", stations);
        return result;
    }

    private static boolean produces(String type) {
        return switch (type) {
            case "agri_evolution:resource_workshop", "agri_evolution:batch_cooking_station",
                 "agri_evolution:vertical_greenhouse", "agri_evolution:botanical_greenhouse", "agri_evolution:produce_depot" -> true;
            default -> false;
        };
    }

    static BlockEntity linkedMachine(ServerPlayer player, FarmLedgerData.Field field, int index) {
        if (index < 0 || index >= field.machines.size() || index >= field.machineTypes.size()) return null;
        var pos = field.machines.get(index);
        var level = player.serverLevel();
        if (!level.hasChunkAt(pos) || !reachable(player, pos)
                || !level.mayInteract(player, pos) || !level.hasChunkAt(pos)) return null;
        var entity = level.getBlockEntity(pos);
        return entity != null && !entity.isRemoved()
                && BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString().equals(field.machineTypes.get(index)) ? entity : null;
    }

    static boolean reachable(ServerPlayer player, BlockPos pos) {
        return player.distanceToSqr(pos.getX()+.5, pos.getY()+.5, pos.getZ()+.5) <= 4096;
    }

    static List<RecipeHolder<ResourceWorkshopRecipe>> workshopRecipes(ServerLevel level, ResourceLocation product) {
        return product == null ? List.of() : level.getRecipeManager().getAllRecipesFor(AERecipes.RESOURCE_WORKSHOP.get()).stream()
                .filter(entry -> id(entry.value().result()).equals(product.toString()))
                .sorted(Comparator.comparing(RecipeHolder::id)).toList();
    }

    static RecipeHolder<ResourceWorkshopRecipe> preferredWorkshopRecipe(ResourceWorkshopBlockEntity workshop,
                                            List<RecipeHolder<ResourceWorkshopRecipe>> recipes) {
        var material = workshop.getItem(ResourceWorkshopBlockEntity.MATERIAL);
        var binder = workshop.getItem(ResourceWorkshopBlockEntity.BINDER);
        return recipes.stream().min(Comparator.comparingInt((RecipeHolder<ResourceWorkshopRecipe> entry) ->
                        Math.max(0, entry.value().tier() - workshop.tier()))
                .thenComparingInt(entry -> missing(entry.value().material(), entry.value().materialCount(), material.copy())
                        + missing(entry.value().binder(), entry.value().binderCount(), binder.copy()))).orElse(null);
    }

    private static void count(Map<String, Integer> stock, Container container, int start, int end) {
        for (int i = start; i < end; i++) {
            var stack = container.getItem(i);
            if (!stack.isEmpty()) stock.merge(id(stack), stack.getCount(), Integer::sum);
        }
    }

    private static void workshopRequests(ResourceWorkshopBlockEntity workshop,
                                          List<RecipeHolder<ResourceWorkshopRecipe>> recipes, CompoundTag station) {
        station.putString("Machine", "workshop");
        station.putInt("Tier", workshop.tier());
        station.putString("Status", workshop.status().name());
        var choice = preferredWorkshopRecipe(workshop, recipes);
        if (choice == null) return;
        var material = workshop.getItem(ResourceWorkshopBlockEntity.MATERIAL).copy();
        var binder = workshop.getItem(ResourceWorkshopBlockEntity.BINDER).copy();
        var best = choice.value();
        station.putString("Result", id(best.result()));
        station.putInt("RequiredTier", best.tier());
        var needs = new ListTag();
        addRequest(needs, choices(best.material()), missing(best.material(), best.materialCount(), material));
        addRequest(needs, choices(best.binder()), missing(best.binder(), best.binderCount(), binder));
        station.put("Needs", needs);
    }

    private static int missing(Ingredient ingredient, int count, ItemStack stack) {
        return Math.max(0, count - (ingredient.test(stack) ? stack.getCount() : 0));
    }

    private static void kitchenRequests(ServerLevel level, BatchCookingBlockEntity kitchen, ResourceLocation focusedItem, CompoundTag station) {
        station.putString("Machine", "kitchen");
        station.putString("Status", kitchen.status().name());
        var order = kitchen.order(0);
        station.putBoolean("Queued", order != null);
        var dish = order != null ? CookingFoods.ALL.get(order.dish()) : CookingFoods.ALL.stream()
                .filter(candidate -> focusedItem != null && BuiltInRegistries.ITEM.getKey(candidate.item().get()).equals(focusedItem))
                .findFirst().orElse(null);
        if (dish == null) return;
        station.putString("Result", "agri_evolution:" + dish.id());
        var recipe = BatchCookingBlockEntity.recipe(level.getRecipeManager(), level.registryAccess(), dish);
        if (recipe == null) {
            station.putString("Status", BatchCookingBlockEntity.Status.RECIPE_UNAVAILABLE.name());
            return;
        }
        var needs = new ListTag();
        var missing = new LinkedHashMap<Choices, Integer>();
        for (var ingredient : kitchen.missingIngredients(recipe)) {
            missing.merge(choices(ingredient), 1, Integer::sum);
        }
        missing.forEach((choices, amount) -> addRequest(needs, choices, amount));
        station.put("Needs", needs);
    }

    private static void addRequest(ListTag requests, Choices choices, int amount) {
        if (amount == 0) return;
        var request = new CompoundTag();
        var options = new ListTag();
        choices.items().forEach(item -> options.add(StringTag.valueOf(item)));
        request.put("Options", options);
        request.putBoolean("More", choices.more());
        request.putInt("Amount", amount);
        requests.add(request);
    }

    private static Choices choices(Ingredient ingredient) {
        var items = Arrays.stream(ingredient.getItems()).map(FarmProduction::id).distinct().toList();
        return new Choices(items.stream().limit(OPTION_LIMIT).toList(), items.size() > OPTION_LIMIT);
    }

    private static String id(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(); }

    private FarmProduction() {}
}
