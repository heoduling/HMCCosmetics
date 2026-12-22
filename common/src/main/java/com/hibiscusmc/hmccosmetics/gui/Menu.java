package com.hibiscusmc.hmccosmetics.gui;

import com.hibiscusmc.hmccosmetics.api.events.PlayerMenuCloseEvent;
import com.hibiscusmc.hmccosmetics.api.events.PlayerMenuOpenEvent;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetics;
import com.hibiscusmc.hmccosmetics.gui.type.ShadingType;
import com.hibiscusmc.hmccosmetics.gui.type.Type;
import com.hibiscusmc.hmccosmetics.gui.type.Types;
import com.hibiscusmc.hmccosmetics.gui.type.types.TypeCosmetic;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import dev.triumphteam.gui.builder.item.ItemBuilder;
import dev.triumphteam.gui.components.GuiType;
import dev.triumphteam.gui.guis.Gui;
import dev.triumphteam.gui.guis.GuiItem;
import io.papermc.paper.datacomponent.item.CustomModelData;
import lombok.Getter;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.DyedItemColor;
import me.lojosho.hibiscuscommons.config.serializer.ItemSerializer;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.hibiscuscommons.util.AdventureUtils;
import me.lojosho.shaded.configurate.ConfigurationNode;
import me.lojosho.shaded.configurate.serialize.SerializationException;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class Menu {

    @Getter
    private final String id;
    @Getter
    private final String title;
    @Getter
    private final int rows;
    @Getter
    private final Long cooldown;
    @Getter
    private final ConfigurationNode config;
    @Getter
    private final String permissionNode;
    private final Map<Integer, List<MenuItem>> items;
    private final Map<Object, Cosmetic> targets = new HashMap<>();
    @Getter
    private final int refreshRate;

    public Menu(String id, @NotNull ConfigurationNode config) {
        this.id = config.node("id").getString(id);
        this.config = config;

        title = config.node("title").getString("chest");
        rows = config.node("rows").getInt(1);
        cooldown = config.node("click-cooldown").getLong(Settings.getDefaultMenuCooldown());
        permissionNode = config.node("permission").getString("");
        refreshRate = config.node("refresh-rate").getInt(-1);

        items = new ConcurrentHashMap<>();
        setupItems();

        Menus.addMenu(this);
    }

    private void setupItems() {
        for (ConfigurationNode config : config.node("items").childrenMap().values()) {

            List<String> slotString;
            try {
                slotString = config.node("slots").getList(String.class);
            } catch (SerializationException e) {
                continue;
            }
            if (slotString == null) {
                MessagesUtil.sendDebugMessages("Unable to get valid slot for " + config.key().toString());
                continue;
            }

            List<Integer> slots = getSlots(slotString);

            if (slots.isEmpty()) {
                MessagesUtil.sendDebugMessages("Slot is empty for " + config.key().toString());
                continue;
            }

            ItemStack item;
            try {
                item = ItemSerializer.INSTANCE.deserialize(ItemStack.class, config.node("item"));
            } catch (SerializationException e) {
                MessagesUtil.sendDebugMessages("Unable to get valid item for " + config.key().toString() + " " + e.getMessage());
                continue;
            }

            if (item == null) {
                MessagesUtil.sendDebugMessages("Something went wrong with the item creation for " + config.key().toString());
                continue;
            }

            int priority = config.node("priority").getInt(1);

            Type type = Types.getDefaultType();
            if (!config.node("type").virtual()) {
                String typeId = config.node("type").getString("");
                if (Types.isType(typeId)) type = Types.getType(typeId);
            }

            if (type instanceof TypeCosmetic) {
                Cosmetic target = Cosmetics.getCosmetic(config.node("cosmetic").getString(""));
                if (target != null) targets.put(config.key(), target);
            }
            for (Integer slot : slots) {
                MenuItem menuItem = new MenuItem(slots, item, type, priority, config);
                if (items.containsKey(slot)) {
                    List<MenuItem> menuItems = items.get(slot);
                    menuItems.add(menuItem);
                    menuItems.sort(priorityCompare);
                    items.put(slot, menuItems);
                } else {
                    items.put(slot, new ArrayList<>(List.of(menuItem)));
                }
            }
        }
    }

    public void openMenu(CosmeticUser user) {
        openMenu(user, false);
    }

    public void openMenu(@NotNull CosmeticUser user, boolean ignorePermission) {
        Player player = user.getPlayer();
        if (player == null) return;
        openMenu(player, user, ignorePermission);
    }

    public void openMenu(@NotNull Player viewer, @NotNull CosmeticHolder cosmeticHolder) {
        openMenu(viewer, cosmeticHolder, false);
    }

    public void openMenu(@NotNull Player viewer, @NotNull CosmeticHolder cosmeticHolder, boolean ignorePermission) {
        if (!ignorePermission && !permissionNode.isEmpty()) {
            if (!viewer.hasPermission(permissionNode) && !viewer.isOp()) {
                MessagesUtil.sendMessage(viewer, "no-permission");
                return;
            }
        }
        final Component component = AdventureUtils.MINI_MESSAGE.deserialize(Hooks.processPlaceholders(viewer, this.title));
        Gui gui = Gui.gui()
                .title(component)
                .type(GuiType.CHEST)
                .inventory((title, owner, type) -> Bukkit.createInventory(owner, rows * 9, title))
                .create();

        gui.setDefaultClickAction(event -> event.setCancelled(true));

        AtomicReference<HMCCScheduler.TaskHandle> task = new AtomicReference<>();
        gui.setOpenGuiAction(event -> {
            Runnable run = () -> {
                if (gui.getInventory().getViewers().isEmpty() && task.get() != null) task.get().cancel();

                updateMenu(viewer, cosmeticHolder, gui, ignorePermission);
            };

            if (refreshRate != -1) {
                task.set(HMCCScheduler.runEntityTimer(viewer, run, 1, refreshRate));
            } else {
                run.run();
            }
        });

        gui.setCloseGuiAction(event -> {
            if (cosmeticHolder instanceof CosmeticUser user) {
                PlayerMenuCloseEvent closeEvent = new PlayerMenuCloseEvent(user, this, event.getReason());
                HMCCScheduler.runEntity(viewer, () -> Bukkit.getPluginManager().callEvent(closeEvent));
            }

            if (task.get() != null) task.get().cancel();
        });

        Runnable openGuiTask = () -> {
            gui.open(viewer);
            updateMenu(viewer, cosmeticHolder, gui, ignorePermission); // fixes shading? I know I do this twice but it's easier than writing a whole new class to deal with this shit
        };

        // API
        if (cosmeticHolder instanceof CosmeticUser user) {
            PlayerMenuOpenEvent event = new PlayerMenuOpenEvent(user, this);
            HMCCScheduler.runEntity(viewer, () -> {
                Bukkit.getPluginManager().callEvent(event);
                if (!event.isCancelled()) {
                    openGuiTask.run();
                }
            });
        }
        // Internal
        else {
            HMCCScheduler.runEntity(viewer, openGuiTask);
        }
    }

    private void updateMenu(Player viewer, CosmeticHolder cosmeticHolder, Gui gui, boolean ignorePermission) {
        StringBuilder title = new StringBuilder(this.title);

        int row = 0;
        switch (Settings.getShadingType()) {
            case TEXT -> {
                for (int i = 0; i < gui.getInventory().getSize(); i++) {
                    // Handles the title
                    if (i % 9 == 0) {
                        if (row == 0) {
                            title.append(Settings.getFirstRowShift()); // Goes back to the start of the gui
                        } else {
                            title.append(Settings.getSequentRowShift());
                        }
                        row += 1;
                    } else {
                        title.append(Settings.getIndividualColumnShift()); // Goes to the next slot
                    }

                    boolean occupied = false;

                    if (items.containsKey(i)) {
                        // Handles the items
                        List<MenuItem> menuItems = items.get(i);
                        MenuItem item = menuItems.getFirst();
                        updateItem(viewer, cosmeticHolder, gui, ignorePermission, i);

                        if (item.type() instanceof TypeCosmetic) {
                            Cosmetic cosmetic = Cosmetics.getCosmetic(item.itemConfig().node("cosmetic").getString(""));
                            if (cosmetic == null) continue;
                            if (cosmeticHolder.hasCosmeticInSlot(cosmetic)) {
                                title.append(Settings.getEquippedCosmeticColor());
                            } else {
                                if (cosmeticHolder.canEquipCosmetic(cosmetic, true)) {
                                    title.append(Settings.getEquipableCosmeticColor());
                                } else {
                                    title.append(Settings.getLockedCosmeticColor());
                                }
                            }
                            occupied = true;
                        }
                    }
                    if (occupied) {
                        title.append(Settings.getBackground().replaceAll("<row>", String.valueOf(row)));
                    } else {
                        title.append(Settings.getClearBackground().replaceAll("<row>", String.valueOf(row)));
                    }
                }
                MessagesUtil.sendDebugMessages("Updated menu with title " + title);
                gui.updateTitle(AdventureUtils.MINI_MESSAGE.deserialize(Hooks.processPlaceholders(viewer, title.toString())));
            }
            case MODERN -> {
                TextColor equippableColor = resolveStateColor(Settings.getEquipableCosmeticColor());
                TextColor equippedColor = resolveStateColor(Settings.getEquippedCosmeticColor());
                TextColor lockedColor = resolveStateColor(Settings.getLockedCosmeticColor());

                for (int i = 0; i < gui.getInventory().getSize(); i++) {
                    if (items.containsKey(i)) {
                        List<MenuItem> menuItems = items.get(i);
                        MenuItem item = menuItems.getFirst();
                        updateItem(viewer, cosmeticHolder, gui, ignorePermission, i, (itemStack -> {
                            // Handles the items
                            if (item.type() instanceof TypeCosmetic) {
                                Cosmetic cosmetic = Cosmetics.getCosmetic(item.itemConfig().node("cosmetic").getString(""));
                                if (cosmetic == null) return;

                                Key itemKey = Key.key("hmccosmetics", cosmetic.getId() + "_shading");
                                itemStack.setData(DataComponentTypes.ITEM_MODEL, itemKey);



                                CustomModelData.Builder builder = CustomModelData.customModelData();
                                if (cosmeticHolder.hasCosmeticInSlot(cosmetic)) builder.addColor(Color.fromRGB(equippedColor.value()));
                                else if (cosmeticHolder.canEquipCosmetic(cosmetic, true)) builder.addColor(Color.fromRGB(equippableColor.value()));
                                else builder.addColor(Color.fromRGB(lockedColor.value()));

                                CustomModelData cmd = itemStack.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
                                if (cmd != null) builder.addFlags(cmd.flags()).addFloats(cmd.floats()).addStrings(cmd.strings());

                                itemStack.setData(DataComponentTypes.CUSTOM_MODEL_DATA, builder.build());
                            }
                        }));
                    }
                }
            }
            case null, default -> {
                for (int i = 0; i < gui.getInventory().getSize(); i++) {
                    if (items.containsKey(i)) {
                        updateItem(viewer, cosmeticHolder, gui, ignorePermission, i);
                    }
                }
            }
        }
    }

    /**
     * Resolves a MiniMessage-formatted color string into a {@link TextColor}, falling back to white
     * if the string is null or carries no explicit color (avoids an NPE when used for MODERN shading dye).
     */
    private static TextColor resolveStateColor(String miniMessage) {
        if (miniMessage == null) return NamedTextColor.WHITE;
        TextColor color = MiniMessage.miniMessage().deserialize(miniMessage).color();
        return color != null ? color : NamedTextColor.WHITE;
    }

    private void updateItem(Player viewer, CosmeticHolder cosmeticHolder, Gui gui, boolean ignorePermission, int slot) {
        updateItem(viewer, cosmeticHolder, gui, ignorePermission, slot, null);
    }

    private void updateItem(Player viewer, CosmeticHolder cosmeticHolder, Gui gui, boolean ignorePermission, int slot, @Nullable Consumer<ItemStack> consumer) {
        if (!items.containsKey(slot)) return;
        List<MenuItem> menuItems = items.get(slot);
        if (menuItems.isEmpty()) return;

        for (MenuItem item : menuItems) {
            Type type = item.type();
            ItemStack itemStack = item.item().clone();
            ItemStack modifiedItem = getMenuItem(viewer, cosmeticHolder, type, item.itemConfig(), itemStack, slot);
            if (consumer != null) {
                // Shading decoration is best-effort: a failure here must never stop the item from
                // being placed, otherwise the whole menu renders empty.
                try {
                    consumer.accept(modifiedItem);
                } catch (Exception e) {
                    MessagesUtil.sendDebugMessages("Failed to apply shading to menu item in slot " + slot + ": " + e.getMessage());
                }
            }
            if (modifiedItem.getType().isAir()) continue;
            GuiItem guiItem = ItemBuilder.from(modifiedItem).asGuiItem();
            guiItem.setAction(event -> {
                if (!allowsClick(viewer, slot, ignorePermission, false)) {
                    event.setCancelled(true);
                    MessagesUtil.sendMessage(viewer, "menu-changed");
                    // Never close a replacement window opened by another callback.
                    HMCCScheduler.runEntityLater(viewer, () -> {
                        if (viewer.getOpenInventory().getTopInventory() == gui.getInventory()) viewer.closeInventory();
                    }, 1);
                    return;
                }
                UUID uuid = viewer.getUniqueId();
                if (Settings.isMenuClickCooldown()) {
                    Long userCooldown = Menus.getCooldown(uuid);
                    if (userCooldown != 0 && (System.currentTimeMillis() - Menus.getCooldown(uuid) <= getCooldown())) {
                        MessagesUtil.sendDebugMessages("Cooldown for " + viewer.getUniqueId() + " System time: " + System.currentTimeMillis() + " Cooldown: " + Menus.getCooldown(viewer.getUniqueId()) + " Difference: " + (System.currentTimeMillis() - Menus.getCooldown(viewer.getUniqueId())));
                        MessagesUtil.sendMessage(viewer, "on-click-cooldown");
                        return;
                    } else {
                        Menus.addCooldown(uuid, System.currentTimeMillis());
                    }
                }
                MessagesUtil.sendDebugMessages("Updated Menu Item in slot number " + slot);
                final ClickType clickType = event.getClick();
                if (type != null && type.getClass() == TypeCosmetic.class) {
                    ((TypeCosmetic) type).runFromMenu(viewer, cosmeticHolder, item.itemConfig(), clickType, this, slot, ignorePermission);
                } else if (type != null) {
                    type.run(viewer, cosmeticHolder, item.itemConfig(), clickType);
                }
                updateMenu(viewer, cosmeticHolder, gui, ignorePermission);
            });

            MessagesUtil.sendDebugMessages("Set an item in slot " + slot + " in the menu of " + getId());
            gui.updateItem(slot, guiItem);
            break;
        }
    }

    @NotNull
    private List<Integer> getSlots(@NotNull List<String> slotString) {
        List<Integer> slots = new ArrayList<>();

        for (String a : slotString) {
            if (a.contains("-")) {
                String[] split = a.split("-");
                int min = Integer.parseInt(split[0]);
                int max = Integer.parseInt(split[1]);
                slots.addAll(getSlots(min, max));
            } else {
                slots.add(Integer.valueOf(a));
            }
        }

        return slots;
    }

    @NotNull
    private List<Integer> getSlots(int small, int max) {
        List<Integer> slots = new ArrayList<>();

        for (int i = small; i <= max; i++) slots.add(i);
        return slots;
    }

    @Contract("_, _, _, _, _, _ -> param4")
    @NotNull
    private ItemStack getMenuItem(Player viewer, CosmeticHolder cosmeticHolder, Type type, ConfigurationNode config, ItemStack itemStack, int slot) {
        if (!itemStack.hasItemMeta()) return itemStack;
        return type.setItem(viewer, cosmeticHolder, config, itemStack, slot);
    }

    public boolean canOpen(Player player) {
        if (permissionNode.isEmpty()) return true;
        return player.isOp() || player.hasPermission(permissionNode);
    }

    /** Most clicks use the same instance. After a reload compare the ordered candidates
     * for this slot, including non-equip actions and competing entries with higher priority. */
    public boolean isCurrentSlot(int slot) {
        return matchesSlot(Menus.getMenu(id), slot, false);
    }

    public boolean allowsClick(Player viewer, int slot, boolean ignorePermission, boolean dyeConfirmation) {
        Menu live = Menus.getMenu(id);
        return live != null && (ignorePermission || live.canOpen(viewer))
                && matchesSlot(live, slot, dyeConfirmation);
    }

    private boolean matchesSlot(Menu live, int slot, boolean dyeConfirmation) {
        if (live == this) return true;
        if (live == null || live.rows != rows || !permissionNode.equals(live.permissionNode)) return false;
        List<MenuItem> before = items.get(slot);
        List<MenuItem> now = live.items.get(slot);
        if (before == null || now == null || before.size() != now.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            MenuItem a = before.get(i);
            MenuItem b = now.get(i);
            Object key = a.itemConfig().key();
            if (a.type() != b.type() || !Objects.equals(key, b.itemConfig().key())) return false;
            Cosmetic target = targets.get(key);
            if (target != null && (live.targets.get(key) == null
                    || target.currentDyeDefinition() != live.targets.get(key))) return false;
            if (!Objects.equals(a.itemConfig().raw(), b.itemConfig().raw())) {
                if (!dyeConfirmation) return false;
                // A changed action list invalidates the reward, not the selected color.
                ConfigurationNode oldNode = a.itemConfig().copy();
                ConfigurationNode newNode = b.itemConfig().copy();
                oldNode.removeChild("actions");
                newNode.removeChild("actions");
                if (!Objects.equals(oldNode.raw(), newNode.raw())) return false;
            }
        }
        return true;
    }

    /** Check the live menu, including the original item key when several entries share a slot. */
    public boolean matchesEquipAction(int slot, Object key, Type type, String cosmetic, List<String> expected) {
        for (MenuItem item : items.getOrDefault(slot, List.of())) {
            ConfigurationNode node = item.itemConfig();
            if (item.type() != type || !Objects.equals(key, node.key())) continue;
            try {
                return cosmetic.equals(node.node("cosmetic").getString())
                        && expected.equals(node.node("actions", "on-equip").getList(String.class, List.of()));
            } catch (SerializationException ignored) {
                return false;
            }
        }
        return false;
    }

    public static Comparator<MenuItem> priorityCompare = Comparator.comparing(MenuItem::priority).reversed();
}
