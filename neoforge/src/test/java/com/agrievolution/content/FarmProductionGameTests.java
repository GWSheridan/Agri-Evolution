package com.agrievolution.content;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("agri_evolution")
@PrefixGameTestTemplate(false)
public final class FarmProductionGameTests {
    @GameTest(template = "empty")
    public static void productionTargetsRespectAccessAndSurviveSave(GameTestHelper helper) {
        var level = helper.getLevel();
        var data = new FarmLedgerData();
        var owner = UUID.randomUUID();
        var visitor = UUID.randomUUID();
        var field = data.create(owner, level.dimension().location().toString(), BlockPos.ZERO, BlockPos.ZERO);
        var item = ResourceLocation.withDefaultNamespace("carrot");
        helper.assertTrue(data.invite(field, owner, field.revision, visitor, false), "Invite the viewer");
        int revision = field.revision;
        helper.assertFalse(data.setTarget(field, visitor, revision, item, 32), "Viewers cannot set production targets");
        helper.assertFalse(data.setTarget(field, owner, revision, item, 4097), "Reject an out-of-range target");
        helper.assertTrue(data.setTarget(field, owner, revision, item, 32), "Owner can set a target");
        helper.assertFalse(data.setTarget(field, owner, revision, item, 0), "Reject a stale removal");
        for (int i = 1; i < FarmLedgerData.MAX_TARGETS; i++) {
            helper.assertTrue(data.setTarget(field, owner, field.revision, ResourceLocation.parse("missing:crop_" + i), 1), "Save a bounded target");
        }
        helper.assertFalse(data.setTarget(field, owner, field.revision, ResourceLocation.withDefaultNamespace("potato"), 2), "Reject a ninth target");
        var restored = FarmLedgerData.load(data.save(new CompoundTag(), level.registryAccess()), level.registryAccess()).fields.get(field.id);
        helper.assertTrue(restored.targets.equals(field.targets) && restored.targets.get(item) == 32, "Targets including missing IDs survive reload");
        var legacy = field.save();
        legacy.remove("Targets");
        helper.assertTrue(FarmLedgerData.readField(legacy).targets.isEmpty(), "An older save opens with no targets");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void ledgerLinksKitchenAndReportsRealShortage(GameTestHelper helper) {
        var level = helper.getLevel();
        var player = helper.makeMockServerPlayerInLevel();
        var pos = helper.absolutePos(new BlockPos(1, 2, 1));
        var workshopPos = pos.east();
        player.teleportTo(pos.getX()+.5, pos.getY(), pos.getZ()+2.5);
        player.getInventory().selected = 0;
        var ledger = new ItemStack(AEItems.FARM_LEDGER.get());
        player.getInventory().setItem(0, ledger);
        var data = FarmLedgerData.get(level);
        var field = data.create(player.getUUID(), level.dimension().location().toString(), pos.below(), pos.below());
        var session = new FarmLedgerService.Session();
        session.selected = field.id;
        data.sessions.put(player.getUUID(), session);
        level.setBlockAndUpdate(pos, AEBlocks.BATCH_COOKING_STATION.get().defaultBlockState());
        level.setBlockAndUpdate(workshopPos, AEBlocks.RESOURCE_WORKSHOP.get().defaultBlockState());
        try {
            for (var machine : new BlockPos[]{pos, workshopPos}) {
                var hit = new BlockHitResult(Vec3.atCenterOf(machine), Direction.UP, machine, false);
                player.gameMode.useItemOn(player, level, ledger, InteractionHand.MAIN_HAND, hit);
            }
            helper.assertTrue(field.machines.size() == 2, "Regular ledger clicks link both workstations");
            var target = ResourceLocation.parse("agri_evolution:rosemary_chicken_tray");
            helper.assertTrue(data.setTarget(field, player.getUUID(), field.revision, target, 16), "Meal target recorded");
            var kitchen = (BatchCookingBlockEntity) level.getBlockEntity(pos);
            var dish = CookingFoods.ALL.stream().filter(candidate -> candidate.id().equals(target.getPath())).findFirst().orElseThrow();
            kitchen.setItem(0, new ItemStack(Items.CHICKEN));
            kitchen.setItem(BatchCookingBlockEntity.FOOD, new ItemStack(dish.item().get(), 3));
            kitchen.setItem(BatchCookingBlockEntity.RETURNS, new ItemStack(Items.BUCKET));
            var far = new BlockPos(25000000, 80, 25000000);
            field.machines.add(far);
            field.machineTypes.add("agri_evolution:resource_workshop");
            var snapshot = FarmProduction.survey(player, field, target);
            helper.assertTrue(snapshot.getInt("Linked") == 3 && snapshot.getInt("Known") == 2
                    && !level.hasChunkAt(far), "Unloaded links remain unknown and are never loaded");
            helper.assertTrue(snapshot.getCompound("Stock").getInt(target.toString()) == 3, "Stock counts the finished stack");
            var kitchenRow = snapshot.getList("Stations", Tag.TAG_COMPOUND).getCompound(0);
            var needs = kitchenRow.getList("Needs", Tag.TAG_COMPOUND);
            helper.assertTrue(needs.size() == 3 && needs.getCompound(0).getList("Options", Tag.TAG_STRING).size() == 2,
                    "Raw chicken counts and the potato request offers both variants");
            helper.assertTrue(kitchen.getItem(0).is(Items.CHICKEN), "Survey has no inventory side effects");

            var greenhousePos = pos.west();
            level.setBlockAndUpdate(greenhousePos, AEBlocks.BOTANICAL_GREENHOUSE.get().defaultBlockState());
            var greenhouse = (BotanicalGreenhouseBlockEntity) level.getBlockEntity(greenhousePos);
            greenhouse.setItem(0, new ItemStack(Items.COPPER_INGOT, 4));
            field.machines.add(greenhousePos);
            field.machineTypes.add("agri_evolution:botanical_greenhouse");
            var coupling = ResourceLocation.parse("agri_evolution:copper_coupling");
            var workshopRow = FarmProduction.survey(player, field, coupling).getList("Stations", Tag.TAG_COMPOUND).getCompound(1);
            var workshopNeeds = workshopRow.getList("Needs", Tag.TAG_COMPOUND);
            helper.assertTrue(workshopRow.getInt("RequiredTier") == 1 && workshopNeeds.size() == 2
                    && workshopNeeds.getCompound(0).getInt("Amount") == 1 && workshopNeeds.getCompound(0).getInt("Stock") == 4,
                    "Workshop requests include ingredients already available from linked greenhouse storage");
        } finally {
            data.fields.remove(field.id);
            data.sessions.remove(player.getUUID());
            data.setDirty();
        }
        helper.succeed();
    }
}
