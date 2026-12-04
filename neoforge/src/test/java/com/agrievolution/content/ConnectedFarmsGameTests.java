package com.agrievolution.content;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder("agri_evolution")
@PrefixGameTestTemplate(false)
public final class ConnectedFarmsGameTests {
    @GameTest(template = "empty")
    public static void produceDepotCraftsAndKeepsAllRows(GameTestHelper test) {
        var level = test.getLevel();
        var input = CraftingInput.of(3, 3, List.of(
                new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.BIRCH_PLANKS),
                ItemStack.EMPTY, new ItemStack(Items.BARREL), ItemStack.EMPTY,
                new ItemStack(Items.SPRUCE_PLANKS), new ItemStack(Items.COPPER_INGOT), new ItemStack(Items.JUNGLE_PLANKS)));
        var recipes = level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING).stream()
                .filter(recipe -> recipe.value().matches(input, level)).toList();
        test.assertTrue(recipes.size() == 1 && recipes.getFirst().value().assemble(input, level.registryAccess()).is(AEItems.PRODUCE_DEPOT.get()),
                "Depot recipe has no competing matches");
        var pos = test.absolutePos(new BlockPos(1, 2, 1));
        level.setBlockAndUpdate(pos, AEBlocks.PRODUCE_DEPOT.get().defaultBlockState());
        var depot = (ProduceDepotBlockEntity) level.getBlockEntity(pos);
        var stack = new ItemStack(Items.CARROT, 23);
        stack.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Stored for planting"));
        depot.setItem(53, stack);
        var player = test.makeMockServerPlayerInLevel();
        player.teleportTo(pos.getX()+.5, pos.getY(), pos.getZ()+1.5);
        var inventory = depot.createMenu(11, player.getInventory());
        test.assertTrue(inventory instanceof ChestMenu && inventory.slots.size() == 90, "Menu exposes all 54 depot slots");
        var restored = new ProduceDepotBlockEntity(pos, depot.getBlockState());
        restored.loadAdditional(depot.saveWithoutMetadata(level.registryAccess()), level.registryAccess());
        test.assertTrue(ItemStack.matches(restored.getItem(53), stack), "Last slot retains its count and components");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void connectedDepotFillsExactlyOneWorkshopJob(GameTestHelper test) {
        var level = test.getLevel();
        var player = test.makeMockServerPlayerInLevel();
        var other = test.makeMockServerPlayerInLevel();
        var depotPos = test.absolutePos(new BlockPos(1, 2, 1));
        var workshopPos = depotPos.east();
        player.teleportTo(depotPos.getX()+.5, depotPos.getY(), depotPos.getZ()+1.5);
        other.teleportTo(depotPos.getX()+.5, depotPos.getY(), depotPos.getZ()+1.5);
        var data = FarmLedgerData.get(level);
        var field = data.create(player.getUUID(), level.dimension().location().toString(), depotPos.below(), depotPos.below());
        var session = new FarmLedgerService.Session();
        session.selected = field.id;
        data.sessions.put(player.getUUID(), session);
        level.setBlockAndUpdate(depotPos, AEBlocks.PRODUCE_DEPOT.get().defaultBlockState());
        level.setBlockAndUpdate(workshopPos, AEBlocks.RESOURCE_WORKSHOP.get().defaultBlockState());
        var depot = (ProduceDepotBlockEntity) level.getBlockEntity(depotPos);
        var workshop = (ResourceWorkshopBlockEntity) level.getBlockEntity(workshopPos);
        var coupling = ResourceLocation.parse("agri_evolution:copper_coupling");
        try {
            var ledger = new ItemStack(AEItems.FARM_LEDGER.get());
            player.getInventory().setItem(0, ledger);
            player.getInventory().selected = 0;
            for (var pos : List.of(depotPos, workshopPos)) {
                player.gameMode.useItemOn(player, level, ledger, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
            }
            test.assertTrue(field.machines.size() == 2, "Ledger right-click links depot and workshop");
            data.setTarget(field, player.getUUID(), field.revision, coupling, 12);
            depot.setItem(53, new ItemStack(Items.COPPER_INGOT, 4));
            FarmSupplies.supply(player, field, workshopPos, coupling);
            test.assertTrue(depot.getItem(53).getCount() == 4 && workshop.getItem(0).isEmpty(),
                    "Missing binder leaves all slots untouched");
            depot.setItem(0, new ItemStack(Items.CLAY_BALL, 4));
            FarmSupplies.supply(other, field, workshopPos, coupling);
            test.assertTrue(workshop.getItem(0).isEmpty(), "An uninvited player cannot transfer stock");
            FarmSupplies.supply(player, field, workshopPos, coupling);
            test.assertTrue(workshop.getItem(0).is(Items.COPPER_INGOT) && workshop.getItem(0).getCount() == 1
                    && workshop.getItem(1).is(Items.CLAY_BALL) && workshop.getItem(1).getCount() == 1
                    && depot.getItem(53).getCount() == 3 && depot.getItem(0).getCount() == 3, "Exactly one recipe transferred");
            FarmSupplies.supply(player, field, workshopPos, coupling);
            test.assertTrue(depot.getItem(53).getCount() == 3, "Repeating a request cannot overfill a job");
            var survey = FarmProduction.survey(player, field, coupling);
            test.assertTrue(survey.getInt("Depots") == 1 && survey.getInt("Known") == 2, "Depot appears in production overview");
        } finally {
            data.fields.remove(field.id);
            data.sessions.remove(player.getUUID());
            data.setDirty();
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void sharedProjectsKeepProgressAndAwardOneBanner(GameTestHelper test) {
        var level = test.getLevel();
        var first = test.makeMockServerPlayerInLevel();
        var second = test.makeMockServerPlayerInLevel();
        var pos = test.absolutePos(new BlockPos(1, 2, 1));
        for (var player : List.of(first, second)) {
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(pos.getX()+.5, pos.getY(), pos.getZ()+.5);
        }
        var data = FarmLedgerData.get(level);
        var field = data.create(first.getUUID(), level.dimension().location().toString(), pos.below(), pos.below());
        var project = FarmProjects.ALL.getFirst();
        try {
            data.invite(field, first.getUUID(), field.revision, second.getUUID(), false);
            second.getInventory().setItem(0, new ItemStack(Items.WHEAT, 32));
            FarmProjects.contribute(second, field, project);
            test.assertTrue(FarmProjects.delivered(field, project, 0) == 0, "Read-only guests do not change projects");
            data.invite(field, first.getUUID(), field.revision, second.getUUID(), true);
            FarmProjects.contribute(second, field, project);
            test.assertTrue(FarmProjects.delivered(field, project, 0) == 32 && second.getInventory().getItem(0).isEmpty(),
                    "Editor could contribute wheat");
            for (int slot = 1; slot < project.goals().size(); slot++) {
                var goal = project.goals().get(slot);
                first.getInventory().setItem(slot, new ItemStack(BuiltInRegistries.ITEM.get(goal.item()), goal.amount()));
            }
            FarmProjects.contribute(first, field, project);
            test.assertTrue(FarmProjects.complete(field, project), "Two players finished the project");
            FarmProjects.claim(second, field, project);
            test.assertTrue(!FarmProjects.claimed(field, project), "An editor cannot claim the owner's display");
            for (int slot = 0; slot < first.getInventory().items.size(); slot++) first.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
            FarmProjects.claim(first, field, project);
            test.assertTrue(!FarmProjects.claimed(field, project), "A full inventory leaves the banner available");
            first.getInventory().setItem(0, ItemStack.EMPTY);
            FarmProjects.claim(first, field, project);
            FarmProjects.claim(first, field, project);
            var banner = first.getInventory().getItem(0);
            test.assertTrue(banner.is(Items.GREEN_BANNER) && banner.has(DataComponents.CUSTOM_NAME) && banner.getCount() == 1,
                    "The owner receives one named placeable banner");
            var restored = FarmLedgerData.readField(field.save());
            test.assertTrue(FarmProjects.complete(restored, project) && FarmProjects.claimed(restored, project),
                    "Completion and the claim persist in the save");
            var old = field.save();
            old.remove("Projects");
            test.assertTrue(!FarmProjects.complete(FarmLedgerData.readField(old), project), "Old fields start without project contributions");
        } finally {
            data.fields.remove(field.id);
            data.setDirty();
        }
        test.succeed();
    }
}
