package com.hibiscusmc.hmccosmetics.gui.type.types;

import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetics;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticArmorType;
import com.hibiscusmc.hmccosmetics.gui.Menu;
import com.hibiscusmc.hmccosmetics.gui.Menus;
import com.hibiscusmc.hmccosmetics.gui.action.Actions;
import com.hibiscusmc.hmccosmetics.gui.special.DyeMenuProvider;
import com.hibiscusmc.hmccosmetics.gui.type.Type;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import me.lojosho.hibiscuscommons.config.serializer.ItemSerializer;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.shaded.configurate.ConfigurationNode;
import me.lojosho.shaded.configurate.serialize.SerializationException;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class TypeCosmetic extends Type {

    public TypeCosmetic(String id) {
        super(id);
    }

    public TypeCosmetic() {
        super("cosmetic");
    }

    @Override
    public void run(Player viewer, CosmeticHolder cosmeticHolder, ConfigurationNode config, ClickType clickType) {
        runFromMenu(viewer, cosmeticHolder, config, clickType, null, -1);
    }

    public void runFromMenu(Player viewer, CosmeticHolder cosmeticHolder, ConfigurationNode config,
                            ClickType clickType, String menuId, int slot) {
        Menu menu = menuId == null ? null : Menus.getMenu(menuId);
        if (menuId == null || menu != null) runFromMenu(viewer, cosmeticHolder, config, clickType, menu, slot, false);
    }

    public void runFromMenu(Player viewer, CosmeticHolder cosmeticHolder, ConfigurationNode config,
                            ClickType clickType, Menu source, int slot, boolean ignorePermission) {
        MessagesUtil.sendDebugMessages("Running Cosmetic Click Type");
        if (config.node("cosmetic").virtual()) {
            MessagesUtil.sendDebugMessages("Cosmetic Config Field Virtual");
            return;
        }
        final String cosmeticName = config.node("cosmetic").getString();
        final Cosmetic cosmetic = Cosmetics.getCosmetic(cosmeticName);
        if (cosmetic == null) {
            MessagesUtil.sendDebugMessages("No Cosmetic Found");
            MessagesUtil.sendMessage(viewer, "invalid-cosmetic");
            return;
        }

        final List<String> actionStrings = new ArrayList<>();
        final ConfigurationNode actionConfig = config.node("actions");

        if (!cosmeticHolder.canEquipCosmetic(cosmetic)) {
            MessagesUtil.sendDebugMessages("No Cosmetic Permission");
            MessagesUtil.sendMessage(viewer, "no-cosmetic-permission");
            try {
                if (!actionConfig.node("no-permission").virtual()) actionStrings.addAll(actionConfig.node("no-permission").getList(String.class));
                if (source == null || source.allowsClick(viewer, slot, ignorePermission, false)) Actions.runActions(viewer, cosmeticHolder, actionStrings);
            } catch (SerializationException e) {
                e.printStackTrace();
            }
            return;
        }

        Cosmetic worn = cosmeticHolder.getCosmetic(cosmetic.getSlot());
        boolean isUnEquippingCosmetic = worn == cosmetic || (cosmeticHolder instanceof CosmeticUser
                && worn != null && worn.currentDyeDefinition() == cosmetic);

        String dyeClick = Settings.getCosmeticDyeClickType();
        String requiredClick;
        if (isUnEquippingCosmetic) requiredClick = Settings.getCosmeticUnEquipClickType();
        else requiredClick = Settings.getCosmeticEquipClickType();

        MessagesUtil.sendDebugMessages("Required click type: " + requiredClick);
        MessagesUtil.sendDebugMessages("Click type: " + clickType.name());

        final boolean isRequiredClick = requiredClick.equalsIgnoreCase("ANY") || requiredClick.equalsIgnoreCase(clickType.name());
        final boolean isDyeClick = dyeClick.equalsIgnoreCase("ANY") || dyeClick.equalsIgnoreCase(clickType.name());

        if (!isRequiredClick) isUnEquippingCosmetic = false;

        MessagesUtil.sendDebugMessages("Running Actions - Handling Cosmetic");

        boolean refreshed = false;
        try {
            Actions.collectClickActions(actionConfig, clickType, actionStrings);

            if (isUnEquippingCosmetic) {
                boolean removed;
                if (cosmeticHolder instanceof CosmeticUser user) {
                    removed = user.removeFromMenu(worn);
                } else {
                    cosmeticHolder.removeCosmeticSlot(cosmetic);
                    removed = cosmeticHolder.getCosmetic(cosmetic.getSlot()) == null;
                }
                if (removed && !actionConfig.node("on-unequip").virtual())
                    actionStrings.addAll(actionConfig.node("on-unequip").getList(String.class));
            } else {
                MessagesUtil.sendDebugMessages("on-equip");
                MessagesUtil.sendDebugMessages("Preparing for on-equip with the following checks:");
                MessagesUtil.sendDebugMessages("CosmeticDyeable? " + cosmetic.isDyeable() + " / isDyeClick? " + isDyeClick + " / isHMCColorActive? " + Hooks.isActiveHook("HMCColor"));
                boolean dye = cosmetic.isDyeable() && isDyeClick && DyeMenuProvider.canOpenDyeMenu();
                if (dye || isRequiredClick) {
                    ConfigurationNode equipAction = actionConfig.node("on-equip");
                    List<String> success = equipAction.virtual() ? List.of() : equipAction.getList(String.class);
                    Runnable equip = dye ? () -> DyeMenuProvider.openMenu(viewer, cosmeticHolder, cosmetic,
                            () -> source == null || source.allowsClick(viewer, slot, ignorePermission, true),
                            () -> {
                                if (!success.isEmpty() && (source == null
                                        || source.allowsClick(viewer, slot, ignorePermission, false))) {
                                    Actions.runActions(viewer, cosmeticHolder, success);
                                }
                            })
                            : () -> cosmeticHolder.addCosmetic(cosmetic);
                    boolean applied;
                    if (cosmeticHolder instanceof CosmeticUser user) {
                        // A legacy provider can equip synchronously. Deferred confirmations run separately.
                        CosmeticUser.MenuResult result = user.applyFromMenu(cosmetic, equip);
                        refreshed = result.refreshed();
                        applied = result.applied();
                    } else {
                        equip.run();
                        applied = !dye && cosmeticHolder.getCosmetic(cosmetic.getSlot()) == cosmetic;
                    }
                    if (applied) actionStrings.addAll(success);
                }
            }

            if (source == null || source.allowsClick(viewer, slot, ignorePermission, false)) Actions.runActions(viewer, cosmeticHolder, actionStrings);

        } catch (SerializationException e) {
            e.printStackTrace();
        }
        // Fixes issue with offhand cosmetics not appearing. Yes, I know this is dumb
        Runnable run = () -> cosmeticHolder.updateCosmetic(cosmetic.getSlot());
        if (cosmetic instanceof CosmeticArmorType) {
            if (((CosmeticArmorType) cosmetic).getEquipSlot().equals(EquipmentSlot.OFF_HAND)) {
                HMCCScheduler.runEntityLater(viewer, run, 1);
            }
        }
        if (!refreshed) run.run();
        MessagesUtil.sendDebugMessages("Finished Type Click Run");
    }

    @Override
    public void run(CosmeticUser user, @NotNull ConfigurationNode config, ClickType clickType) {
        run(user.getPlayer(), user, config, clickType);
    }

    @Override
    public ItemStack setItem(CosmeticUser user, ConfigurationNode config, ItemStack itemStack, int slot) {
        return setItem(user.getPlayer(), user, config, itemStack, slot);
    }

    @Override
    public ItemStack setItem(@NotNull Player viewer, @NotNull CosmeticHolder cosmeticHolder, @NotNull ConfigurationNode config, @NotNull ItemStack itemStack, int slot) {
        if (itemStack.hasItemMeta()) itemStack.setItemMeta(processItemMeta(viewer, itemStack.getItemMeta()));
        else MessagesUtil.sendDebugMessages("ItemStack has no ItemMeta?");

        if (config.node("cosmetic").virtual()) {
            return itemStack;
        }
        String cosmeticName = config.node("cosmetic").getString();
        Cosmetic cosmetic = Cosmetics.getCosmetic(cosmeticName);
        if (cosmetic == null) {
            return itemStack;
        }

        if (cosmeticHolder.hasCosmeticInSlot(cosmetic) && !config.node("equipped-item").virtual()) {
            MessagesUtil.sendDebugMessages("GUI Equipped Item");
            ConfigurationNode equippedItem = config.node("equipped-item").copy();

            // If not defined, use the item defined in the regular item
            try {
                if (equippedItem.node("material").virtual()) equippedItem.node("material").set(config.node("item", "material").getString());
            } catch (SerializationException e) {
                e.printStackTrace();
            }

            try {
                itemStack = ItemSerializer.INSTANCE.deserialize(ItemStack.class, equippedItem);
            } catch (SerializationException e) {
                throw new RuntimeException(e);
            }
            MessagesUtil.sendDebugMessages("Equipped Item: " + itemStack);
            if (itemStack.hasItemMeta()) itemStack.setItemMeta(processItemMeta(viewer, itemStack.getItemMeta()));
            else MessagesUtil.sendDebugMessages("ItemStack has no ItemMeta in equipped item?");
            return itemStack;
        }

        if (!cosmeticHolder.canEquipCosmetic(cosmetic, true) && !config.node("locked-item").virtual()) {
            MessagesUtil.sendDebugMessages("GUI Locked Item");
            ConfigurationNode lockedItem = config.node("locked-item").copy();

            // If not defined, use the item defined in the regular item
            try {
                if (lockedItem.node("material").virtual()) lockedItem.node("material").set(config.node("item", "material").getString());
            } catch (SerializationException e) {
                e.printStackTrace();
            }

            try {
                itemStack = ItemSerializer.INSTANCE.deserialize(ItemStack.class, lockedItem);
            } catch (SerializationException e) {
                throw new RuntimeException(e);
            }
            if (itemStack.hasItemMeta()) itemStack.setItemMeta(processItemMeta(viewer, itemStack.getItemMeta()));
            else MessagesUtil.sendDebugMessages("ItemStack has no ItemMeta in locked item?");
            return itemStack;
        }
        return itemStack;
    }
}
