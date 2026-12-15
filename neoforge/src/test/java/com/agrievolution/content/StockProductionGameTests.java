package com.agrievolution.content;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("agri_evolution")
@PrefixGameTestTemplate(false)
public final class StockProductionGameTests {
    private static final ResourceLocation COUPLING = ResourceLocation.parse("agri_evolution:copper_coupling");

    @GameTest(template = "empty")
    public static void stockLimitUsesFinishedGoodsAndWaitsForUnloadedLinks(GameTestHelper test) {
        var level = test.getLevel();
        var owner = test.makeMockServerPlayerInLevel();
        var pos = new BlockPos(1, 2, 1);
        var depot = (ProduceDepotBlockEntity) place(test, pos, AEBlocks.PRODUCE_DEPOT.get());
        var workshop = (ResourceWorkshopBlockEntity) place(test, pos.east(), AEBlocks.RESOURCE_WORKSHOP.get());
        var data = FarmLedgerData.get(level);
        var field = field(owner, depot, workshop);
        var item = BuiltInRegistries.ITEM.get(COUPLING);
        try {
            data.setTarget(field, owner.getUUID(), field.revision, COUPLING, 4);
            workshop.setItem(ResourceWorkshopBlockEntity.MATERIAL, new ItemStack(item, 9));
            workshop.setItem(ResourceWorkshopBlockEntity.OUTPUT, new ItemStack(item, 2));
            depot.setItem(53, new ItemStack(item, 2));
            test.assertTrue(FarmProduction.stock(owner, field, COUPLING) == 4, "Stock includes finished output and depot contents only");
            test.assertTrue(FarmLogistics.stockCheck(field.targets.get(COUPLING), FarmProduction.stock(owner, field, COUPLING))
                    == FarmLogistics.StockCheck.TARGET_REACHED, "Reaching a target pauses supply");
            depot.removeItem(53, 1);
            test.assertTrue(FarmLogistics.stockCheck(field.targets.get(COUPLING), FarmProduction.stock(owner, field, COUPLING))
                    == FarmLogistics.StockCheck.READY, "Taking finished stock allows another job");
            var far = new BlockPos(25000000, 80, 25000000);
            field.machines.add(far);
            field.machineTypes.add("agri_evolution:produce_depot");
            test.assertTrue(FarmLogistics.stockCheck(field.targets.get(COUPLING), FarmProduction.stock(owner, field, COUPLING))
                    == FarmLogistics.StockCheck.INCOMPLETE && !level.hasChunkAt(far), "A partial count pauses production without loading chunks");
        } finally {
            data.fields.remove(field.id);
            data.setDirty();
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void depotRoutingKeepsRemaindersAndNeverMovesContainerReturns(GameTestHelper test) {
        var pos = new BlockPos(1, 2, 1);
        var depot = (ProduceDepotBlockEntity) place(test, pos, AEBlocks.PRODUCE_DEPOT.get());
        var kitchen = (BatchCookingBlockEntity) place(test, pos.east(), AEBlocks.BATCH_COOKING_STATION.get());
        for (int slot = 0; slot < ProduceDepotBlockEntity.SIZE; slot++) depot.setItem(slot, new ItemStack(Items.STICK, 64));
        var product = new ItemStack(Items.BREAD, 3);
        product.set(DataComponents.CUSTOM_NAME, Component.literal("Supper delivery"));
        depot.setItem(53, product.copyWithCount(63));
        kitchen.setItem(BatchCookingBlockEntity.FOOD, product);
        kitchen.setItem(BatchCookingBlockEntity.RETURNS, new ItemStack(Items.BOWL));
        FarmSupplies.deliver(kitchen, depot, () -> false);
        test.assertTrue(depot.getItem(53).getCount() == 63 && kitchen.getItem(BatchCookingBlockEntity.FOOD).getCount() == 3,
                "Revoked access leaves both inventories untouched");
        FarmSupplies.deliver(kitchen, depot, () -> true);
        test.assertTrue(depot.getItem(53).getCount() == 64 && ItemStack.matches(kitchen.getItem(BatchCookingBlockEntity.FOOD), product.copyWithCount(2))
                && FarmSupplies.outputBlocked(FarmProduction.stockSlots(kitchen), depot), "One item fits and the named remainder stays in the kitchen");
        depot.setItem(52, ItemStack.EMPTY);
        FarmSupplies.deliver(kitchen, depot, () -> true);
        test.assertTrue(ItemStack.matches(depot.getItem(52), product.copyWithCount(2)) && kitchen.getItem(BatchCookingBlockEntity.FOOD).isEmpty()
                && kitchen.getItem(BatchCookingBlockEntity.RETURNS).is(Items.BOWL), "New space takes only finished meals and preserves the container return");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void routeSettingsKeepOwnerAccessAndMigrateExistingAutomation(GameTestHelper test) {
        var level = test.getLevel();
        var owner = test.makeMockServerPlayerInLevel();
        var guest = test.makeMockServerPlayerInLevel();
        var pos = new BlockPos(1, 2, 1);
        var depot = (ProduceDepotBlockEntity) place(test, pos, AEBlocks.PRODUCE_DEPOT.get());
        var workshop = (ResourceWorkshopBlockEntity) place(test, pos.east(), AEBlocks.RESOURCE_WORKSHOP.get());
        var data = FarmLedgerData.get(level);
        var field = field(owner, depot, workshop);
        guest.teleportTo(owner.getX(), owner.getY(), owner.getZ());
        for (var actor : List.of(owner, guest)) actor.getInventory().setItem(0, new ItemStack(AEItems.FARM_LEDGER.get()));
        try {
            var legacy = new CompoundTag();
            var saved = new CompoundTag();
            saved.putUUID("Field", field.id);
            saved.putString("Product", COUPLING.toString());
            legacy.put("LedgerSupply", saved);
            workshop.autoSupply = FarmLogistics.load(legacy, true);
            test.assertTrue(workshop.autoSupply.enabled() && !workshop.autoSupply.stockLimit() && workshop.autoSupply.outputDepot() == null,
                    "Existing automatic supply loads with its original behaviour");
            data.invite(field, owner.getUUID(), field.revision, guest.getUUID(), true);
            var config = new CompoundTag();
            config.putLong("Pos", workshop.getBlockPos().asLong());
            config.putBoolean("Limit", true);
            config.putLong("Depot", depot.getBlockPos().asLong());
            FarmLogistics.configure(guest, field, config, "route");
            test.assertFalse(workshop.autoSupply.stockLimit(), "A guest cannot change production settings");
            FarmLogistics.configure(owner, field, config, "route");
            test.assertTrue(workshop.autoSupply.stockLimit() && workshop.autoSupply.outputDepot().equals(depot.getBlockPos()),
                    "Owner can select a linked depot and enable stock limits");
            config.putBoolean("Enabled", false);
            FarmLogistics.configure(owner, field, config, "autoSupply");
            var restored = new ResourceWorkshopBlockEntity(workshop.getBlockPos(), workshop.getBlockState());
            restored.loadAdditional(workshop.saveWithoutMetadata(level.registryAccess()), level.registryAccess());
            test.assertTrue(!restored.autoSupply.enabled() && restored.autoSupply.equals(workshop.autoSupply), "Pausing and saving retains the route settings");
        } finally {
            data.fields.remove(field.id);
            data.setDirty();
        }
        test.succeed();
    }

    private static BlockEntity place(GameTestHelper test, BlockPos pos, Block block) {
        var absolute = test.absolutePos(pos);
        test.getLevel().setBlockAndUpdate(absolute, block.defaultBlockState());
        return test.getLevel().getBlockEntity(absolute);
    }

    private static FarmLedgerData.Field field(ServerPlayer owner, BlockEntity first, BlockEntity second) {
        var pos = first.getBlockPos();
        owner.setGameMode(GameType.SURVIVAL);
        owner.teleportTo(pos.getX()+.5, pos.getY(), pos.getZ()+1.5);
        var level = owner.serverLevel();
        var field = FarmLedgerData.get(level).create(owner.getUUID(), level.dimension().location().toString(), pos.below(), pos.below());
        for (var entity : List.of(first, second)) {
            field.machines.add(entity.getBlockPos());
            field.machineTypes.add(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
        }
        return field;
    }
}
