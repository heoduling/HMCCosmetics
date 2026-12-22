package com.hibiscusmc.hmccosmetics.gui.special.impl;

import com.hibiscusmc.hmccolor.HMCColorApi;
import com.hibiscusmc.hmccolor.shaded.gui.guis.Gui;
import com.hibiscusmc.hmccolor.shaded.gui.guis.GuiItem;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.gui.special.DyeMenu;
import com.hibiscusmc.hmccosmetics.gui.special.DyeMenuProvider;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.hibiscuscommons.nms.NMSHandlers;
import me.lojosho.hibiscuscommons.util.AdventureUtils;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

public class HMCColorDyeMenu implements DyeMenu {

    @Override
    public void openMenu(@NotNull Player viewer, @NotNull CosmeticHolder cosmeticHolder, @NotNull Cosmetic cosmetic) {
        openMenu(viewer, cosmeticHolder, cosmetic, () -> {});
    }

    @Override
    public void openMenu(Player viewer, CosmeticHolder cosmeticHolder, Cosmetic cosmetic, Runnable onEquip) {
        var confirm = DyeMenuProvider.confirmation(viewer, cosmeticHolder, cosmetic, onEquip);
        final int outputSlot = Settings.getDyeMenuOutputSlot();
        ItemStack originalItem = cosmetic.getItem();
        if (originalItem == null || !cosmetic.isDyeable()) return;

        Gui gui = HMCColorApi.createColorMenu(viewer);
        gui.updateTitle(AdventureUtils.MINI_MESSAGE.deserialize(Hooks.processPlaceholders(viewer, Settings.getDyeMenuName())));
        gui.setItem(Settings.getDyeMenuInputSlot(), new GuiItem(originalItem));
        gui.setDefaultTopClickAction(event -> {
            if (event.getSlot() == outputSlot) {
                ItemStack item = event.getInventory().getItem(outputSlot);
                if (item == null) return;

                Color color = NMSHandlers.getHandler().getUtilHandler().getColor(item);
                if (color == null) return;

                event.setCancelled(true);
                var inventory = event.getInventory();
                viewer.setItemOnCursor(new ItemStack(Material.AIR));
                confirm.accept(color);
                HMCCScheduler.runEntityLater(viewer, () -> {
                    if (viewer.getOpenInventory().getTopInventory() == inventory) viewer.closeInventory();
                    cosmeticHolder.updateCosmetic(cosmetic.getSlot());
                }, 2);
            } else event.setCancelled(true);
        });

        gui.setPlayerInventoryAction(event -> event.setCancelled(true));
        gui.setCloseGuiAction(event -> {});
        gui.open(viewer);
    }

    @Override
    public void reload() {
        // Nothing
    }
}
