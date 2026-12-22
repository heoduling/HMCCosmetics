package com.hibiscusmc.hmccosmetics.cosmetic.types;

import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.config.section.SlotOptionConfig;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.behavior.CosmeticUpdateBehavior;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.util.HMCCInventoryUtils;
import com.hibiscusmc.hmccosmetics.util.packets.HMCCPacketManager;
import com.google.common.collect.Multimap;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import io.papermc.paper.datacomponent.item.ItemLore;
import me.lojosho.hibiscuscommons.HibiscusCommonsPlugin;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.hibiscuscommons.util.InventoryUtils;
import me.lojosho.hibiscuscommons.nms.MinecraftVersion;
import me.lojosho.hibiscuscommons.nms.NMSHandlers;
import me.lojosho.shaded.configurate.ConfigurationNode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class CosmeticArmorType extends Cosmetic implements CosmeticUpdateBehavior {
    private final EquipmentSlot equipSlot;
    private static volatile HiddenArmorTooltips<?> hiddenArmor;
    private volatile PreparedTemplate prepared;
    private volatile DefaultAttributes defaults;
    private boolean configured;

    public void markConfigured() {
        configured = true;
    }

    public boolean isConfigured() {
        return configured;
    }

    // Each optimization can fail independently. Only the first failure should log.
    private enum Refresh {
        TEMPLATE, EQUIPMENT, ATTRIBUTES;

        private volatile boolean enabled;

        void check(Runnable test) {
            try {
                test.run();
                enabled = true;
                HMCCosmeticsPlugin.getInstance().getLogger().info("Armor refresh " + this + ": enabled");
            } catch (RuntimeException | LinkageError failure) {
                enabled = false;
                HMCCosmeticsPlugin.getInstance().getLogger().info("Armor refresh " + this + ": fallback (" + failure + ")");
            }
        }

        synchronized void disable(Throwable failure) {
            if (!enabled) return;
            enabled = false;
            HMCCosmeticsPlugin.getInstance().getLogger().warning("Armor refresh " + this + ": fallback (" + failure + ")");
        }
    }

    public static void initializeHiddenArmor() {
        try {
            // TOOLTIP_DISPLAY is absent from the 1.21.4 compile API.
            var type = (DataComponentType.Valued<?>) DataComponentTypes.class.getField("TOOLTIP_DISPLAY").get(null);
            HiddenArmorTooltips<?> candidate = HiddenArmorTooltips.create(type);
            candidate.verify();
            hiddenArmor = candidate;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hiddenArmor = null;
            HMCCosmeticsPlugin.getInstance().getLogger().info("Hidden armor components: fallback (" + unavailable + ")");
            return;
        }
        HMCCosmeticsPlugin.getInstance().getLogger().info("Hidden armor components: enabled");
        Refresh.TEMPLATE.check(PreparedTemplate::verify);
        Refresh.EQUIPMENT.check(hiddenArmor::verifyReads);
        Refresh.ATTRIBUTES.check(DefaultAttributes::verify);
    }

    // Only the three flag combinations on an unmodified button are reusable, never the stack.
    private record HiddenArmorTooltips<T>(DataComponentType.Valued<T> type, T enchants, T attributes, T both) {
        static <T> HiddenArmorTooltips<T> create(DataComponentType.Valued<T> type) {
            return new HiddenArmorTooltips<>(type, flags(type, ItemFlag.HIDE_ENCHANTS),
                    flags(type, ItemFlag.HIDE_ATTRIBUTES), flags(type, ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES));
        }

        private static <T> T flags(DataComponentType.Valued<T> type, ItemFlag... flags) {
            ItemStack button = new ItemStack(Material.OAK_BUTTON);
            ItemMeta meta = button.getItemMeta();
            meta.addItemFlags(flags);
            button.setItemMeta(meta);
            return java.util.Objects.requireNonNull(button.getData(type));
        }

        void verify() {
            ItemStack physical = new ItemStack(Material.DIAMOND_HELMET);
            physical.addUnsafeEnchantment(Enchantment.UNBREAKING, 1);
            for (int mask = 0; mask < 4; mask++) {
                boolean hideEnchants = (mask & 1) != 0;
                boolean hideAttributes = (mask & 2) != 0;
                ItemStack expected = new ItemStack(Material.OAK_BUTTON);
                ItemMeta meta = expected.getItemMeta();
                meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                if (hideEnchants) meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
                if (hideAttributes) meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
                expected.setItemMeta(meta);

                ItemStack actual = new ItemStack(Material.OAK_BUTTON);
                if (!isPlain(actual) || isPlain(expected)) throw new IllegalStateException("Unexpected button defaults");
                apply(actual, physical, true, hideEnchants, hideAttributes);
                if (!expected.equals(actual)) throw new IllegalStateException("Armor round trip failed for flags " + mask);
            }
        }

        boolean isPlain(ItemStack item) {
            return !item.isDataOverridden(type) && !item.isDataOverridden(DataComponentTypes.ENCHANTMENTS)
                    && item.getEnchantments().isEmpty();
        }

        // Unknown tooltip combinations need the full ItemMeta interpretation.
        int flags(ItemStack physical) {
            if (!physical.isDataOverridden(type)) return 0;
            T value = physical.getData(type);
            if (enchants.equals(value)) return 1;
            if (attributes.equals(value)) return 2;
            return both.equals(value) ? 3 : -1;
        }

        void verifyReads() {
            ItemStack sample = new ItemStack(Material.DIAMOND_HELMET);
            if (flags(sample) != 0) throw new IllegalStateException("Unexpected default tooltip");
            for (int mask = 0; mask < 4; mask++) {
                ItemStack item = sample.clone();
                if ((mask & 1) != 0) item.setData(DataComponentTypes.ITEM_NAME, Component.text("sample",
                        NamedTextColor.BLUE));
                if ((mask & 2) != 0) item.setData(DataComponentTypes.CUSTOM_NAME, Component.text("sample",
                        NamedTextColor.RED));
                apply(item, sample, false, (mask & 1) != 0, (mask & 2) != 0);
                if (flags(item) != mask || !readName(item).equals(getEquipmentName(item, item.getItemMeta()))) {
                    throw new IllegalStateException("Unexpected equipment metadata for flags " + mask);
                }
            }
        }

        void apply(ItemStack item, ItemStack physical, boolean copyEnchants, boolean hideEnchants, boolean hideAttributes) {
            if (copyEnchants) {
                var enchantments = physical.getData(DataComponentTypes.ENCHANTMENTS);
                if (enchantments != null && !enchantments.enchantments().isEmpty()) {
                    item.setData(DataComponentTypes.ENCHANTMENTS, enchantments);
                }
            }
            if (hideEnchants || hideAttributes) {
                item.setData(type, hideEnchants ? (hideAttributes ? both : enchants) : attributes);
            }
        }
    }

    private boolean isPlainHiddenArmor(ItemStack item, HiddenArmorTooltips<?> tooltips) {
        if (tooltips == null || getClass() != CosmeticArmorType.class || item.getType() != Material.OAK_BUTTON) return false;
        boolean matches = switch (equipSlot) {
            case HEAD -> "helmet".equals(getId());
            case CHEST -> "chestplate".equals(getId());
            case LEGS -> "leggings".equals(getId());
            case FEET -> "boots".equals(getId());
            default -> false;
        };
        return matches && tooltips.isPlain(item);
    }

    public CosmeticArmorType(String id, ConfigurationNode config) {
        super(id, config);

        EquipmentSlot slot = HMCCInventoryUtils.getEquipmentSlot(getSlot());
        if (slot == null) {
            // Hypothetically it shouldn't be null, but it was happening on some random servers? Adding this just in case
            throw new IllegalArgumentException("Invalid slot for cosmetic armor type: " + getSlot() + " in " + id + " cosmetic config.");
        }
        this.equipSlot = slot;
    }

    @Override
    public void dispatchUpdate(@NotNull CosmeticUser user) {
        dispatchUpdate(user, null);
    }

    public void dispatchUpdate(@NotNull CosmeticUser user, Player selfOnly) {
        if (user.isInWardrobe()) return;
        Entity entity = Bukkit.getEntity(user.getUniqueId());
        if (entity == null) return;
        if (Settings.getSlotOption(equipSlot).isRequireEmpty() && entity instanceof HumanEntity humanEntity) {
            if (!humanEntity.getInventory().getItem(equipSlot).getType().isAir()) return;
        }
        ItemStack item = getItem(user);
        user.cacheEquipmentDisplay(this, item);
        if (item == null) return;
        HMCCPacketManager.equipmentSlotUpdate(entity.getEntityId(), equipSlot, item,
                selfOnly == null ? HMCCPacketManager.getViewers(entity.getLocation()) : List.of(selfOnly));
    }

    public ItemStack getItem(@NotNull CosmeticUser user) {
        return user.getUserCosmeticItem(this);
    }

    public final void clearRefreshCache() {
        prepared = null;
        defaults = null;
    }

    /** Only the ordinary armor refresh owns this path. Packet and API inputs keep their original builders. */
    public ItemStack getUpdateItem(CosmeticUser user) {
        if (user.isHidden()) return getItem(user);
        ItemStack source = getItem();
        if (source == null || !isPlainHiddenArmor(source, hiddenArmor)) {
            if (prepared != null || defaults != null) clearRefreshCache();
            return getItem(user, user.getUserCosmeticItem(this, source));
        }
        ItemStack item = null;
        if (!Settings.isItemProcessingDisplayName() || !Settings.isItemProcessingLore()) {
            if (prepared != null) prepared = null;
        } else if (Refresh.TEMPLATE.enabled && user.getCosmeticColor(getSlot()) == null) {
            item = prepareTemplate(user, source);
        }
        if (item == null) item = user.getUserCosmeticItem(this, source);
        Player player = user.getPlayer();
        if (player == null) return null;
        return buildItem(user, item, player.getInventory().getItem(equipSlot), false, true);
    }

    private ItemStack prepareTemplate(CosmeticUser user, ItemStack source) {
        PreparedTemplate entry = prepared;
        String id = getId();
        try {
            if (entry == null || !entry.id.equals(id) || entry.source.getAmount() != source.getAmount()
                    || !entry.source.equals(source)) {
                entry = PreparedTemplate.create(source, id);
                prepared = entry;
            }
        } catch (RuntimeException | LinkageError failure) {
            Refresh.TEMPLATE.disable(failure);
            return null;
        }
        if (entry.clean == null) return null;
        String name = Hooks.processPlaceholders(user.getPlayer(), entry.name);
        String owner = user.getEntity().getUniqueId().toString();
        if (entry.name.equals(name)) {
            try {
                return entry.copyFor(owner);
            } catch (RuntimeException | LinkageError failure) {
                Refresh.TEMPLATE.disable(failure);
            }
        }
        // The hook has already run. Rebuild from the untouched template, never from a partially edited copy.
        return PreparedTemplate.build(source, id, name, owner);
    }

    // A null record is unchecked. A null clean stack records an ineligible source, never a player's output.
    @SuppressWarnings("deprecation")
    private record PreparedTemplate(ItemStack source, String id, String name, ItemStack clean) {
        static PreparedTemplate create(ItemStack source, String id) {
            if (source.hasItemMeta()) {
                ItemMeta meta = source.getItemMeta();
                if (meta.hasDisplayName() && !meta.hasLore() && meta.getPersistentDataContainer().isEmpty()) {
                    String name = meta.getDisplayName();
                    if (!name.contains("%")) return new PreparedTemplate(source, id, name, build(source, id, name, null));
                }
            }
            return new PreparedTemplate(source, id, null, null);
        }

        static ItemStack build(ItemStack source, String id, String name, String owner) {
            ItemStack copy = source.clone();
            ItemMeta meta = copy.getItemMeta();
            meta.setDisplayName(name);
            meta.setLore(List.of());
            meta.getPersistentDataContainer().set(HMCCInventoryUtils.getCosmeticKey(), PersistentDataType.STRING, id);
            if (owner != null) meta.getPersistentDataContainer().set(InventoryUtils.getOwnerKey(), PersistentDataType.STRING, owner);
            if (!copy.setItemMeta(meta)) throw new IllegalStateException("Cannot apply armor template");
            return copy;
        }

        ItemStack copyFor(String owner) {
            ItemStack copy = clean.clone();
            if (!copy.editPersistentDataContainer(pdc -> pdc.set(InventoryUtils.getOwnerKey(), PersistentDataType.STRING, owner))) {
                throw new IllegalStateException("Cannot write armor owner");
            }
            return copy;
        }

        static void verify() {
            ItemStack source = new ItemStack(Material.OAK_BUTTON);
            source.setData(DataComponentTypes.CUSTOM_NAME, Component.text("sample"));
            PreparedTemplate entry = Objects.requireNonNull(create(source, "helmet"));
            ItemStack first = entry.copyFor("one");
            if (!entry.copyFor("two").equals(build(source, "helmet", entry.name, "two"))
                    || !first.equals(build(source, "helmet", entry.name, "one"))
                    || entry.clean.getItemMeta().getPersistentDataContainer().has(InventoryUtils.getOwnerKey())) {
                throw new IllegalStateException("Armor owner round trip failed");
            }
        }
    }

    public ItemStack getItem(@NotNull CosmeticUser user, ItemStack cosmeticItem) {
        if (cosmeticItem == null) return null;
        Player player = user.getPlayer();
        if (player == null) return null;
        ItemStack equipment = player.getInventory().getItem(equipSlot);
        // Preserve the original virtual dispatch for custom armor types.
        if (getClass() != CosmeticArmorType.class) return getItem(user, cosmeticItem, equipment);
        return buildItem(user, cosmeticItem, equipment, false, false);
    }

    /** Builds a cosmetic using the equipment's already rendered packet copy when available. */
    public ItemStack getItem(@NotNull CosmeticUser user, ItemStack cosmeticItem, @NotNull ItemStack physicalEquippedItem) {
        return buildItem(user, cosmeticItem, physicalEquippedItem, true, false);
    }

    private ItemStack buildItem(CosmeticUser user, ItemStack cosmeticItem, ItemStack physicalEquippedItem,
                                boolean packetDisplay, boolean refresh) {
        if (cosmeticItem == null || user.getPlayer() == null) return null;
        if (physicalEquippedItem.getType().isAir()) return cosmeticItem;

        SlotOptionConfig slotOption = Settings.getSlotOption(equipSlot);
        HiddenArmorTooltips<?> tooltips = hiddenArmor;
        boolean plain = isPlainHiddenArmor(cosmeticItem, tooltips);
        int flags = -1;
        Component name = null;
        if (refresh && plain && Refresh.EQUIPMENT.enabled) {
            try {
                flags = tooltips.flags(physicalEquippedItem);
                if (flags >= 0 && slotOption.isEquipmentNamePassThrough()) name = readName(physicalEquippedItem);
            } catch (RuntimeException | LinkageError failure) {
                flags = -1;
                Refresh.EQUIPMENT.disable(failure);
            }
        }
        ItemMeta physicalMeta = flags < 0 ? physicalEquippedItem.getItemMeta() : null;
        boolean passLore = slotOption.isEquipmentNamePassThrough() || slotOption.isEquipmentLorePassThrough();
        boolean hideEnchants = slotOption.isAddEnchantments() && (flags >= 0 ? (flags & 1) != 0
                : physicalMeta != null && physicalMeta.hasItemFlag(ItemFlag.HIDE_ENCHANTS));
        boolean hideAttributes = slotOption.isEquipmentAttributesPassThrough() && (flags >= 0 ? (flags & 2) != 0
                : physicalMeta != null && physicalMeta.hasItemFlag(ItemFlag.HIDE_ATTRIBUTES));
        if (plain) {
            tooltips.apply(cosmeticItem, physicalEquippedItem, slotOption.isAddEnchantments() && (flags >= 0 || physicalMeta != null),
                    hideEnchants, hideAttributes);
            if (passLore) cosmeticItem.setData(DataComponentTypes.LORE,
                    mergedLore(user, cosmeticItem, physicalEquippedItem, physicalMeta, slotOption, packetDisplay, name));
        } else {
            Map<Enchantment, Integer> enchantments = slotOption.isAddEnchantments() && physicalMeta != null
                    ? physicalMeta.getEnchants() : Map.of();
            ItemMeta cosmeticMeta = passLore || !enchantments.isEmpty() || hideEnchants || hideAttributes
                    ? cosmeticItem.getItemMeta() : null;
            if (cosmeticMeta != null) {
                ItemLore mergedLore = null;
                for (Map.Entry<Enchantment, Integer> enchantment : enchantments.entrySet()) {
                    cosmeticMeta.addEnchant(enchantment.getKey(), enchantment.getValue(), true);
                }
                if (passLore) {
                    if (HibiscusCommonsPlugin.isOnPaper() && !NMSHandlers.getVersion().isLower(MinecraftVersion.v1_21_4)) {
                        mergedLore = mergedLore(user, cosmeticItem, physicalEquippedItem, physicalMeta, slotOption, packetDisplay, null);
                    } else {
                        addEquipmentLore(user, cosmeticMeta, physicalEquippedItem, physicalMeta, slotOption, packetDisplay);
                    }
                }
                if (hideEnchants) cosmeticMeta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
                if (hideAttributes) cosmeticMeta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
                cosmeticItem.setItemMeta(cosmeticMeta);
                // Apply after meta writeback so its original lore cannot overwrite the merged component.
                if (mergedLore != null) cosmeticItem.setData(DataComponentTypes.LORE, mergedLore);
            }
        }
        if (slotOption.isEquipmentAttributesPassThrough()) {
            if (refresh && plain && Refresh.ATTRIBUTES.enabled) {
                cosmeticItem = applyDefaultAttributes(cosmeticItem, physicalEquippedItem);
            } else {
                addEquipmentAttributes(cosmeticItem, physicalEquippedItem);
            }
        }

        if (slotOption.isAddElytraComponent()
                && HibiscusCommonsPlugin.isOnPaper()
                && (physicalEquippedItem.getType() == Material.ELYTRA
                || physicalEquippedItem.hasData(DataComponentTypes.GLIDER))) {
            cosmeticItem.setData(DataComponentTypes.GLIDER);
        }
        if (NMSHandlers.getVersion().isLower(MinecraftVersion.v1_21_4)) return cosmeticItem;
        // Past this point, we know the server is over 1.21.4
        if (slotOption.isItemDamagePassThrough() && HibiscusCommonsPlugin.isOnPaper()) {
            if (physicalEquippedItem.hasData(DataComponentTypes.MAX_DAMAGE))
                cosmeticItem.setData(DataComponentTypes.MAX_DAMAGE, physicalEquippedItem.getData(DataComponentTypes.MAX_DAMAGE));
            if (physicalEquippedItem.hasData(DataComponentTypes.DAMAGE))
                cosmeticItem.setData(DataComponentTypes.DAMAGE, physicalEquippedItem.getData(DataComponentTypes.DAMAGE));
        }
        if (slotOption.isEquipmentExtraPassThrough() && HibiscusCommonsPlugin.isOnPaper()) {
            addExtraComponents(cosmeticItem, physicalEquippedItem, slotOption.getEquipmentExtraComponents());
        }
        // Basically, if force offhand is off AND there is no item in an offhand slot, then the equipment packet to add the cosmetic
        return cosmeticItem;
    }

    private void addEquipmentLore(CosmeticUser user, ItemMeta cosmeticMeta, ItemStack physicalEquippedItem,
                                  ItemMeta physicalMeta, SlotOptionConfig slotOption, boolean packetDisplay) {
        List<Component> lore = new ArrayList<>();
        if (slotOption.isEquipmentNamePassThrough()) {
            lore.addAll(user.formatEquipmentName(this, Settings.getEquipmentNameFormat(),
                    getEquipmentName(physicalEquippedItem, physicalMeta), packetDisplay));
        }
        if (slotOption.isEquipmentLorePassThrough() && physicalMeta != null && physicalMeta.hasLore()) {
            List<Component> physicalLore = physicalMeta.lore();
            if (physicalLore != null) lore.addAll(physicalLore);
        }
        if (cosmeticMeta.hasLore()) {
            List<Component> cosmeticLore = cosmeticMeta.lore();
            if (cosmeticLore != null) lore.addAll(cosmeticLore);
        }

        cosmeticMeta.lore(lore);
    }

    private ItemLore mergedLore(CosmeticUser user, ItemStack item, ItemStack physical, ItemMeta meta,
                                SlotOptionConfig options, boolean packetDisplay, Component resolvedName) {
        String format = Settings.getEquipmentNameFormat();
        List<Component> name = options.isEquipmentNamePassThrough()
                ? user.formatEquipmentName(this, format, resolvedName != null ? resolvedName : getEquipmentName(physical, meta), packetDisplay)
                : List.of();
        return user.mergeEquipmentLore(this, format, name,
                options.isEquipmentLorePassThrough() ? physical.getData(DataComponentTypes.LORE) : null,
                item.getData(DataComponentTypes.LORE), packetDisplay);
    }

    private static Component readName(ItemStack item) {
        if (item.isDataOverridden(DataComponentTypes.CUSTOM_NAME)) {
            Component custom = item.getData(DataComponentTypes.CUSTOM_NAME);
            if (custom != null) return custom;
        }
        if (item.isDataOverridden(DataComponentTypes.ITEM_NAME)) {
            Component name = item.getData(DataComponentTypes.ITEM_NAME);
            if (name != null) return name;
        }
        return Component.translatable(item.translationKey());
    }

    private static Component getEquipmentName(ItemStack physicalEquippedItem, ItemMeta physicalMeta) {
        if (physicalMeta != null) {
            if (physicalMeta.hasCustomName()) return physicalMeta.customName();
            if (physicalMeta.hasDisplayName()) return physicalMeta.displayName();
            if (physicalMeta.hasItemName()) return physicalMeta.itemName();
        }
        return Component.translatable(physicalEquippedItem.translationKey());
    }

    private record DefaultAttributes(ItemAttributeModifiers physical, ItemAttributeModifiers template,
                                     ItemAttributeModifiers merged) {
        static void verify() {
            var key = DataComponentTypes.ATTRIBUTE_MODIFIERS;
            ItemStack physical = new ItemStack(Material.DIAMOND_HELMET);
            ItemStack expected = new ItemStack(Material.OAK_BUTTON);
            ItemStack actual = expected.clone();
            addEquipmentAttributes(expected, physical);
            if (!expected.isDataOverridden(key) || physical.isDataOverridden(key) || actual.isDataOverridden(key)) {
                throw new IllegalStateException("Unexpected default attributes");
            }
            actual.setData(key, Objects.requireNonNull(expected.getData(key)));
            if (!actual.equals(expected)) throw new IllegalStateException("Attribute round trip failed");
        }
    }

    private ItemStack applyDefaultAttributes(ItemStack item, ItemStack physical) {
        var key = DataComponentTypes.ATTRIBUTE_MODIFIERS;
        ItemAttributeModifiers raw = null;
        ItemAttributeModifiers base = null;
        try {
            if (!physical.isDataOverridden(key) && !item.isDataOverridden(key)) {
                raw = physical.getData(key);
                base = item.getData(key);
                DefaultAttributes last = defaults;
                if (last != null && last.physical.equals(raw) && Objects.equals(last.template, base)) {
                    // Keep the original intact if a server rejects the cached component.
                    ItemStack copy = item.clone();
                    copy.setData(key, last.merged);
                    return copy;
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            Refresh.ATTRIBUTES.disable(failure);
            raw = null;
        }

        addEquipmentAttributes(item, physical);
        if (raw != null) {
            try {
                if (item.isDataOverridden(key) && item.hasData(key)) {
                    defaults = new DefaultAttributes(raw, base, Objects.requireNonNull(item.getData(key)));
                }
            } catch (RuntimeException | LinkageError failure) {
                Refresh.ATTRIBUTES.disable(failure);
            }
        }
        return item;
    }

    private static void addEquipmentAttributes(ItemStack cosmeticItem, ItemStack physicalEquippedItem) {
        if (!HibiscusCommonsPlugin.isOnPaper() || NMSHandlers.getVersion().isLower(MinecraftVersion.v1_21_4)) {
            addLegacyEquipmentAttributes(cosmeticItem, physicalEquippedItem);
            return;
        }
        if (!physicalEquippedItem.hasData(DataComponentTypes.ATTRIBUTE_MODIFIERS)) return;

        ItemAttributeModifiers physicalModifiers = physicalEquippedItem.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (physicalModifiers == null || physicalModifiers.modifiers().isEmpty()) return;

        ItemAttributeModifiers cosmeticModifiers = cosmeticItem.hasData(DataComponentTypes.ATTRIBUTE_MODIFIERS)
                ? cosmeticItem.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS)
                : null;
        ItemAttributeModifiers.Builder builder = ItemAttributeModifiers.itemAttributes();
        Set<NamespacedKey> modifierKeys = new HashSet<>();

        if (cosmeticModifiers != null) {
            for (ItemAttributeModifiers.Entry entry : cosmeticModifiers.modifiers()) addAttribute(builder, entry, modifierKeys);
        }
        for (ItemAttributeModifiers.Entry entry : physicalModifiers.modifiers()) addAttribute(builder, entry, modifierKeys);

        cosmeticItem.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, builder);
    }

    private static void addAttribute(ItemAttributeModifiers.Builder builder, ItemAttributeModifiers.Entry entry, Set<NamespacedKey> modifierKeys) {
        if (!modifierKeys.add(entry.modifier().getKey())) return;
        EquipmentSlotGroup group = entry.getGroup();
        if (group == null) {
            builder.addModifier(entry.attribute(), entry.modifier());
        } else {
            builder.addModifier(entry.attribute(), entry.modifier(), group);
        }
    }

    private static void addLegacyEquipmentAttributes(ItemStack cosmeticItem, ItemStack physicalEquippedItem) {
        ItemMeta physicalMeta = physicalEquippedItem.getItemMeta();
        if (physicalMeta == null || !physicalMeta.hasAttributeModifiers()) return;
        ItemMeta cosmeticMeta = cosmeticItem.getItemMeta();
        if (cosmeticMeta == null) return;

        Multimap<Attribute, AttributeModifier> attributeModifiers = physicalMeta.getAttributeModifiers();
        if (attributeModifiers == null) return;
        for (Map.Entry<Attribute, AttributeModifier> entry : attributeModifiers.entries()) {
            cosmeticMeta.addAttributeModifier(entry.getKey(), entry.getValue());
        }
        cosmeticItem.setItemMeta(cosmeticMeta);
    }

    private void addExtraComponents(ItemStack cosmeticItem, ItemStack physicalEquippedItem, List<String> componentNames) {
        if (componentNames.isEmpty()) return;

        Set<String> normalizedNames = new HashSet<>();
        for (String componentName : componentNames) normalizedNames.add(normalizeComponentName(componentName));
        cosmeticItem.copyDataFrom(physicalEquippedItem, componentType -> isExtraComponent(componentType, normalizedNames));
    }

    private boolean isExtraComponent(DataComponentType componentType, Set<String> componentNames) {
        String key = normalizeComponentName(componentType.getKey().getKey());
        String namespacedKey = normalizeComponentName(componentType.getKey().asString());
        return componentNames.contains(key) || componentNames.contains(namespacedKey);
    }

    private String normalizeComponentName(String componentName) {
        return componentName.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    @NotNull
    public EquipmentSlot getEquipSlot() {
        return this.equipSlot;
    }
}
