package com.agrievolution.content;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class FarmProjects {
    public record Goal(ResourceLocation item, int amount) {}
    public record Project(String id, String name, Supplier<Item> banner, List<Goal> goals) {}
    record Progress(int[] delivered, boolean claimed) {}

    public static final List<Project> ALL = List.of(
            new Project("harvest_share", "Harvest Share", () -> Items.GREEN_BANNER, List.of(
                    goal("minecraft:wheat", 32), goal("minecraft:carrot", 24), goal("agri_evolution:barley", 16))),
            new Project("irrigation_fund", "Irrigation Fund", () -> Items.ORANGE_BANNER, List.of(
                    goal("agri_evolution:copper_coupling", 12), goal("agri_evolution:soil_conditioner", 8),
                    goal("agri_evolution:reinforced_bracket", 4))),
            new Project("community_supper", "Community Supper", () -> Items.PURPLE_BANNER, List.of(
                    goal("agri_evolution:rosemary_chicken_tray", 12), goal("agri_evolution:mint_pea_soup", 12),
                    goal("agri_evolution:harvest_trifle", 12)))
    );

    public static int delivered(FarmLedgerData.Field field, Project project, int goal) {
        var progress = field.projects.get(project.id());
        return progress == null ? 0 : progress.delivered()[goal];
    }

    public static boolean complete(FarmLedgerData.Field field, Project project) {
        for (int i = 0; i < project.goals().size(); i++) {
            if (delivered(field, project, i) < project.goals().get(i).amount()) return false;
        }
        return true;
    }

    public static boolean claimed(FarmLedgerData.Field field, Project project) {
        var progress = field.projects.get(project.id());
        return progress != null && progress.claimed();
    }

    static String contribute(ServerPlayer player, FarmLedgerData.Field field, Project project) {
        if (project == null || !field.canEdit(player.getUUID())) return "Choose an editable project.";
        if (!player.mayBuild() || !FarmLedgerService.nearby(player, field)) return "You must be near the field to contribute.";
        if (complete(field, project)) return "This project is complete.";
        var progress = field.projects.computeIfAbsent(project.id(), id -> new Progress(new int[project.goals().size()], false));
        var inventory = player.getInventory();
        int contributed = 0;
        for (int i = 0; i < project.goals().size(); i++) {
            var goal = project.goals().get(i);
            int remaining = goal.amount() - progress.delivered()[i];
            var item = BuiltInRegistries.ITEM.get(goal.item());
            for (int slot = 0; slot < inventory.items.size() && remaining > 0; slot++) {
                var stack = inventory.items.get(slot);
                if (!stack.is(item) || stack.isEmpty()) continue;
                int amount = Math.min(stack.getCount(), remaining);
                inventory.items.set(slot, stack.copyWithCount(stack.getCount() - amount));
                progress.delivered()[i] += amount;
                remaining -= amount;
                contributed += amount;
            }
        }
        if (contributed == 0) return "Carry goods requested by this project.";
        FarmLedgerData.get(player.serverLevel()).changed(field);
        inventory.setChanged();
        return complete(field, project) ? project.name() + " is complete." : "Contributed " + contributed + " items.";
    }

    static String claim(ServerPlayer player, FarmLedgerData.Field field, Project project) {
        if (!field.owner.equals(player.getUUID())) return "The field owner can claim the banner.";
        if (!player.mayBuild() || !FarmLedgerService.nearby(player, field)) return "You must be near the field to claim the banner.";
        if (project == null || !complete(field, project) || claimed(field, project)) return "No banner is ready to claim.";
        var inventory = player.getInventory();
        int slot = inventory.getFreeSlot();
        if (slot < 0) return "Clear a slot in your main inventory to claim the banner.";
        var banner = new ItemStack(project.banner().get());
        banner.set(DataComponents.CUSTOM_NAME, Component.literal(field.name + " • " + project.name()));
        inventory.items.set(slot, banner);
        field.projects.put(project.id(), new Progress(field.projects.get(project.id()).delivered(), true));
        FarmLedgerData.get(player.serverLevel()).changed(field);
        inventory.setChanged();
        return "Banner claimed. Place it at your farm to display the achievement.";
    }

    static Project find(String id) {
        return ALL.stream().filter(project -> project.id().equals(id)).findFirst().orElse(null);
    }

    static CompoundTag save(Map<String, Progress> projects) {
        var tag = new CompoundTag();
        projects.forEach((id, progress) -> {
            var entry = new CompoundTag();
            entry.putIntArray("Delivered", progress.delivered().clone());
            entry.putBoolean("Claimed", progress.claimed());
            tag.put(id, entry);
        });
        return tag;
    }

    static void load(CompoundTag tag, Map<String, Progress> projects) {
        for (var project : ALL) {
            if (!tag.contains(project.id(), Tag.TAG_COMPOUND)) continue;
            var entry = tag.getCompound(project.id());
            var delivered = entry.getIntArray("Delivered").clone();
            if (delivered.length != project.goals().size()) continue;
            boolean complete = true;
            for (int i = 0; i < delivered.length; i++) {
                int amount = project.goals().get(i).amount();
                delivered[i] = Math.clamp(delivered[i], 0, amount);
                complete &= delivered[i] == amount;
            }
            projects.put(project.id(), new Progress(delivered, complete && entry.getBoolean("Claimed")));
        }
    }

    private static Goal goal(String item, int amount) { return new Goal(ResourceLocation.parse(item), amount); }

    private FarmProjects() {}
}
