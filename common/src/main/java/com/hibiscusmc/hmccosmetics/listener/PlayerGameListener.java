package com.hibiscusmc.hmccosmetics.listener;

import com.hibiscusmc.hmccosmetics.api.events.PlayerCosmeticPostEquipEvent;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.config.WardrobeSettings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticBackpackType;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticArmorType;
import me.lojosho.hibiscuscommons.HibiscusCommonsPlugin;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticBalloonType;
import com.hibiscusmc.hmccosmetics.gui.Menu;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.user.manager.UserWardrobeManager;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import com.hibiscusmc.hmccosmetics.util.HMCCInventoryUtils;
import com.hibiscusmc.hmccosmetics.util.HMCCServerUtils;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import com.hibiscusmc.hmccosmetics.util.packets.HMCCPacketManager;
import me.lojosho.hibiscuscommons.api.events.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class PlayerGameListener implements Listener {
    private static final long[] TELEPORT_REFRESH_DELAYS = {4L, 20L, 60L};
    private static final long[] LOADED_TELEPORT_REFRESH_DELAYS = {4L};

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerClick(@NotNull InventoryClickEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getWhoClicked().getUniqueId());
        if (user == null) return;
        if (user.isInWardrobe()) {
            event.setCancelled(true);
            return;
        }

        // || !event.getClickedInventory().getType().equals(InventoryType.PLAYER)
        if (event.getClick().isShiftClick()) return;
        MessagesUtil.sendDebugMessages("inventoryclickevent");
        //if (event.getSlotType() != InventoryType.SlotType.ARMOR) return;
        ItemStack item = event.getCurrentItem();
        if (item == null) return;

        if (Settings.isDestroyLooseCosmetics() && HMCCInventoryUtils.isCosmeticItem(event.getCurrentItem())) {
            MessagesUtil.sendDebugMessages("remvoe item");
            event.getWhoClicked().getInventory().removeItem(event.getCurrentItem());
        }

        EquipmentSlot slot = getArmorSlot(item.getType());
        if (slot == null) return;
        CosmeticSlot cosmeticSlot = HMCCInventoryUtils.BukkitCosmeticSlot(slot);
        if (cosmeticSlot == null) return;
        if (!user.hasCosmeticInSlot(cosmeticSlot)) return;
        if (event.getWhoClicked() instanceof Player player) user.scheduleClickRefresh(player, cosmeticSlot);
        MessagesUtil.sendDebugMessages("Event fired, updated cosmetic " + cosmeticSlot);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerShift(PlayerToggleSneakEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer().getUniqueId());

        if (user == null) return;
        if (!event.isSneaking()) return;
        if (!user.isInWardrobe()) return;

        Menu menu = user.getWardrobeManager().getLastOpenMenu();
        if (menu == null) return;
        menu.openMenu(user);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer().getUniqueId());
        if (user == null || !user.isInWardrobe()) return;

        event.setCancelled(true);
        user.leaveWardrobe(false);
    }

    public static void handleTeleport(Player player, Location location, boolean unloadedChunk, boolean changedWorld) {
        CosmeticUser user = CosmeticUsers.getUser(player.getUniqueId());

        MessagesUtil.sendDebugMessages("Player Teleport Packet");
        if (user == null) {
            MessagesUtil.sendDebugMessages("user is null");
            return;
        }

        if (shouldIgnoreWardrobeTeleport(user, location)) return;

        if (user.isInWardrobe()) {
            user.leaveWardrobe(false);
            return;
        }

        if (changedWorld && unloadedChunk && user.hasCosmeticInSlot(CosmeticSlot.BALLOON)) {
            user.despawnBalloon();
        }

        long[] delays = unloadedChunk ? TELEPORT_REFRESH_DELAYS : LOADED_TELEPORT_REFRESH_DELAYS;
        for (long delay : delays) {
            HMCCScheduler.runEntityLater(player, () -> refreshTeleportCosmetics(player, user), delay);
        }
    }

    private static void refreshTeleportCosmetics(Player player, CosmeticUser user) {
        if (user.getEntity() == null || user.isInWardrobe()) return; // fixes disconnecting when in wardrobe (the entity stuff)

        if (Settings.getDisabledWorlds().contains(player.getWorld().getName())) {
            user.hideCosmetics(CosmeticUser.HiddenReason.WORLD);
        } else {
            user.showCosmetics(CosmeticUser.HiddenReason.WORLD);
        }

        if (user.hasCosmeticInSlot(CosmeticSlot.BACKPACK)) user.respawnBackpack();
        if (user.hasCosmeticInSlot(CosmeticSlot.BALLOON)) user.respawnBalloon();
        user.updateCosmetic(CosmeticSlot.BACKPACK);
        user.updateCosmetic(CosmeticSlot.BALLOON);
    }

    public static boolean shouldIgnoreWardrobeTeleport(Player player, Location location) {
        CosmeticUser user = CosmeticUsers.getUser(player);
        return user != null && shouldIgnoreWardrobeTeleport(user, location);
    }

    private static boolean shouldIgnoreWardrobeTeleport(CosmeticUser user, Location location) {
        if (!user.isInWardrobe()) return false;
        UserWardrobeManager wardrobeManager = user.getWardrobeManager();
        if (wardrobeManager == null) return true;
        if (wardrobeManager.getWardrobeStatus() != UserWardrobeManager.WardrobeStatus.RUNNING) return true;

        Location viewingLocation = wardrobeManager.getViewingLocation();
        if (viewingLocation.getWorld() == null || location.getWorld() == null) return false;
        return viewingLocation.getWorld().equals(location.getWorld()) && viewingLocation.distanceSquared(location) < 4;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerHit(EntityDamageByEntityEvent event) {
        Entity entity = event.getEntity();
        if (!entity.getPersistentDataContainer().has(HMCCServerUtils.getCosmemeticMobKey(), PersistentDataType.BOOLEAN)) return;
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerDamaged(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        CosmeticUser user = CosmeticUsers.getUser(player);
        if (user == null) return;
        if (user.isInWardrobe()) {
            if (WardrobeSettings.isPreventDamage()) {
                event.setCancelled(true);
                return;
            }
            if (WardrobeSettings.isDamagedKicked()) user.leaveWardrobe(false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerPoseChange(EntityPoseChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        handleBackpackPose(player, event.getPose());
    }

    public static void handleBackpackPose(Player player, Pose pose) {
        CosmeticUser user = CosmeticUsers.getUser(player);
        if (user == null || user.isInWardrobe()) return;
        if (!user.hasCosmeticInSlot(CosmeticSlot.BACKPACK)) return;
        if (isBackpackHiddenPose(pose)) {
            if (user.isHidingBackpackPose() && !user.isBackpackSpawned()) return;
            user.despawnBackpack();
            user.setHidingBackpackPose(true);
            return;
        }
        if (!user.isHidingBackpackPose()) return;
        user.setHidingBackpackPose(false);
        HMCCScheduler.runEntityLater(player, () -> {
            CosmeticUser currentUser = CosmeticUsers.getUser(player);
            if (currentUser == null || currentUser.isInWardrobe()) return;
            if (isBackpackHiddenPose(player.getPose())) return;
            ItemStack currentItem = player.getInventory().getItemInMainHand();
            if (currentItem.containsEnchantment(Enchantment.RIPTIDE)) return;
            currentUser.respawnBackpack();
            currentUser.updateCosmetic(CosmeticSlot.BACKPACK);
        }, 1);
    }

    private static boolean isBackpackHiddenPose(Pose pose) {
        return pose.equals(Pose.SLEEPING) || pose.equals(Pose.SWIMMING) || pose.equals(Pose.FALL_FLYING) || pose.equals(Pose.SPIN_ATTACK);
    }

    static boolean usesNativeHelmetChange(CosmeticUser user) {
        if (user.getClass() != CosmeticUser.class || !HibiscusCommonsPlugin.isOnPaper()
                || !Settings.getSlotOption(EquipmentSlot.HEAD).isRequireEmpty()) return false;
        Cosmetic helmet = user.getCosmetic(CosmeticSlot.HELMET);
        return helmet != null && helmet.getClass() == CosmeticArmorType.class;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerArmorDamage(PlayerItemDamageEvent event) {
        MessagesUtil.sendDebugMessages("PlayerItemDamageEvent");

        EquipmentSlot slot = null;
        for (EquipmentSlot armorSlot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)) {
            ItemStack armorItem = event.getPlayer().getInventory().getItem(armorSlot);
            if (armorItem == null) continue;
            if (armorItem.isSimilar(event.getItem())) {
                slot = armorSlot;
                break;
            }
        }

        if (slot == null) return;

        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer().getUniqueId());
        if (user == null) return;
        CosmeticSlot cosmeticSlot = HMCCInventoryUtils.BukkitCosmeticSlot(slot);

        if (!user.hasCosmeticInSlot(cosmeticSlot)) {
            MessagesUtil.sendDebugMessages("No cosmetic in " + cosmeticSlot);
            return;
        }

        HMCCScheduler.runEntityLater(event.getPlayer(), () -> {
            if (CosmeticUsers.getUser(event.getPlayer()) != user) return;
            // For an empty-only helmet, Paper's armor change has already restored the cosmetic on break.
            if (cosmeticSlot == CosmeticSlot.HELMET && usesNativeHelmetChange(user)
                    && event.getPlayer().getInventory().getItem(EquipmentSlot.HEAD).getType().isAir()) return;
            MessagesUtil.sendDebugMessages("PlayerItemDamageEvent UpdateCosmetic " + cosmeticSlot);
            user.updateCosmetic(cosmeticSlot);
        }, 2);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerOffhandSwap(PlayerSwapHandItemsEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer().getUniqueId());
        if (user == null) return;
        if (user.isInWardrobe()) {
            UserWardrobeManager wardrobeManager = user.getWardrobeManager();
            if (wardrobeManager != null && WardrobeSettings.getRotationMode() == WardrobeSettings.RotationMode.MANUAL) {
                wardrobeManager.toggleManualRotationAxis();
            }
            event.setCancelled(true);
            return;
        }
        // Really need to look into optimization of this
        HMCCScheduler.runEntityLater(event.getPlayer(), () -> {
            if (event.isCancelled() || CosmeticUsers.getUser(event.getPlayer()) != user || user.getEntity() == null) return;
            user.updateCosmetic(CosmeticSlot.OFFHAND);
            List<Player> viewers = HMCCPacketManager.getViewers(user.getEntity().getLocation());
            if (viewers.isEmpty()) return;
            viewers.remove(user.getPlayer());
            HMCCPacketManager.equipmentSlotUpdate(user.getEntity().getEntityId(), EquipmentSlot.HAND, event.getPlayer().getInventory().getItemInMainHand(), viewers);
        }, 2);
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerPickupItem(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player)) return;
        CosmeticUser user = CosmeticUsers.getUser(event.getEntity().getUniqueId());
        if (user == null) return;
        if (user.isInWardrobe()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerPotionEffect(EntityPotionEffectEvent event) {
        if (!event.getModifiedType().equals(PotionEffectType.INVISIBILITY)) return;
        if (!event.getEntityType().equals(EntityType.PLAYER)) return;
        Player player = (Player) event.getEntity();
        CosmeticUser user = CosmeticUsers.getUser(player);
        if (user == null) return;
        if (event.getAction().equals(EntityPotionEffectEvent.Action.ADDED)) {
            user.hideCosmetics(CosmeticUser.HiddenReason.POTION);
            return;
        }
        if (event.getAction().equals(EntityPotionEffectEvent.Action.CLEARED) || event.getAction().equals(EntityPotionEffectEvent.Action.REMOVED)) {
            user.showCosmetics(CosmeticUser.HiddenReason.POTION);
            return;
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onMainHandSwitch(PlayerItemHeldEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;

        if (user.isInWardrobe()) {
            UserWardrobeManager wardrobeManager = user.getWardrobeManager();
            int slot = event.getNewSlot();
            if (wardrobeManager != null) {
                if (slot <= 3) wardrobeManager.rotateNpcByScroll(true);
                else if (slot >= 5) wardrobeManager.rotateNpcByScroll(false);
            }
            event.setCancelled(true);
            Player player = event.getPlayer();
            HMCCScheduler.runEntityLater(player, () -> {
                CosmeticUser currentUser = CosmeticUsers.getUser(player);
                if (currentUser == null || !currentUser.isInWardrobe()) return;
                player.getInventory().setHeldItemSlot(4);
            }, 1);
            return;
        }

        //NMSHandlers.getHandler().slotUpdate(event.getPlayer(), event.getPreviousSlot());
        if (user.hasCosmeticInSlot(CosmeticSlot.MAINHAND)) {
            HMCCScheduler.runEntityLater(event.getPlayer(), () -> {
                user.updateCosmetic(CosmeticSlot.MAINHAND);
            }, 2);
        }

        // #84, #214 Riptides mess with backpacks, additional logic to reapply cosmetic backpack
        final ItemStack currentItem = event.getPlayer().getInventory().getItem(event.getNewSlot());
        if (user.hasCosmeticInSlot(CosmeticSlot.BACKPACK)) {
            if (isItemHasRiptide(currentItem)) {
                user.despawnBackpack();
            } else {
                if (user.isHidingBackpackPose()) return;
                if (!user.isBackpackSpawned()) {
                    final Cosmetic cosmetic = user.getCosmetic(CosmeticSlot.BACKPACK);
                    user.spawnBackpack((CosmeticBackpackType) cosmetic);
                }
            }
        }
    }

    private boolean isItemHasRiptide(@Nullable ItemStack item) {
        if (item == null) return false;
        if (!item.hasItemMeta()) return false;
        return item.containsEnchantment(Enchantment.RIPTIDE);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerDeath(PlayerDeathEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getEntity());
        if (user == null) return;

        if (user.isInWardrobe()) user.leaveWardrobe(false);

        if (Settings.isUnapplyOnDeath() && !event.getEntity().hasPermission("hmccosmetics.unapplydeath.bypass")) {
            user.removeCosmetics();
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerGamemodeSwitch(PlayerGameModeChangeEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        if (user.isInWardrobe()) user.leaveWardrobe(true);

        if (Settings.isDisabledGamemodesEnabled()) {
            if (Settings.getDisabledGamemodes().contains(event.getNewGameMode().toString())) {
                user.hideCosmetics(CosmeticUser.HiddenReason.GAMEMODE);
            } else {
                user.showCosmetics(CosmeticUser.HiddenReason.GAMEMODE);
            }
        }

        if (Settings.isDestroyLooseCosmetics()) {
            ItemStack[] equippedArmor = event.getPlayer().getInventory().getArmorContents();
            if (equippedArmor.length == 0) return;
            for (ItemStack armor : equippedArmor) {
                if (HMCCInventoryUtils.isCosmeticItem(armor)) armor.setAmount(0);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerCosmeticEquip(PlayerCosmeticPostEquipEvent event) {
        CosmeticUser user = event.getUser();
        if (user.isInWardrobe() && event.getCosmetic().getSlot().equals(CosmeticSlot.BALLOON)) {
            if (user.getBalloonManager() == null) {
                MessagesUtil.sendDebugMessages("Balloon Manager is null? " + user.getEntity().getName());
                return;
            }
            CosmeticBalloonType cosmetic = (CosmeticBalloonType) event.getCosmetic();
            Location npclocation = user.getWardrobeManager().getNpcLocation().clone().add(cosmetic.getScaledBalloonOffset(user));
            // We know that no other entity besides a regular player will be in the wardrobe
            List<Player> viewer = List.of(user.getPlayer());
            user.getBalloonManager().getPufferfish().spawnPufferfish(npclocation.clone().add(cosmetic.getScaledBalloonOffset(user)), viewer);
            HMCCPacketManager.sendLeashPacket(user.getBalloonManager().getPufferfishBalloonId(), user.getWardrobeManager().getNPC_ID(), viewer);
            HMCCPacketManager.sendTeleportPacket(user.getBalloonManager().getPufferfishBalloonId(), npclocation, false, viewer);
            user.getBalloonManager().setLocation(npclocation);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
	public void onPlayerMounted(EntityMountEvent event) {
		if (event.getEntity() instanceof Player player) {
            CosmeticUser user = CosmeticUsers.getUser(player);
            if (user == null) return;

            HMCCScheduler.runEntityLater(player, user::respawnBackpack, 1);
		}
	}

	@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
	public void onPlayerDismounted(EntityDismountEvent event) {
		if (event.getDismounted() instanceof Player player) {
            CosmeticUser user = CosmeticUsers.getUser(player);
            if (user == null) return;

            HMCCScheduler.runEntityLater(player, user::respawnBackpack, 1);
		}
	}

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEntityEvent event) {
        final Player player = event.getPlayer();
        final Entity entity = event.getRightClicked();
        // Balloons are technically actual entities, so we need to cancel any interactions with them
        if (!entity.getPersistentDataContainer().has(HMCCServerUtils.getCosmemeticMobKey(), PersistentDataType.BOOLEAN)) return;
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerVanish(HibiscusPlayerVanishEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        user.hideCosmetics(CosmeticUser.HiddenReason.PLUGIN);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerUnVanish(HibiscusPlayerUnVanishEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        if (!user.isHidden()) return;
        user.showCosmetics(CosmeticUser.HiddenReason.PLUGIN);
    }

    // These emote mostly handles emotes from other plugins, such as ItemsAdder
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerPlayEmote(HibiscusPlayerEmotePlayEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        user.hideCosmetics(CosmeticUser.HiddenReason.EMOTE);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerEndEmote(HibiscusPlayerEmoteEndEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        user.showCosmetics(CosmeticUser.HiddenReason.EMOTE);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerHibiscusPose(HibiscusPlayerPoseEvent event) {
        if (event.isGettingUp()) return;
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        user.hideCosmetics(CosmeticUser.HiddenReason.PLUGIN);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerHibiscusGetUpPose(HibiscusPlayerPoseEvent event) {
        if (!event.isGettingUp()) return;
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null) return;
        user.showCosmetics(CosmeticUser.HiddenReason.PLUGIN);
    }

    @Nullable
    private EquipmentSlot getArmorSlot(final Material material) {
        for (final EquipmentSlot slot : EquipmentSlot.values()) {
            final Set<Material> armorItems = ARMOR_ITEMS.get(slot);
            if (armorItems == null) continue;
            if (armorItems.contains(material)) return slot;
        }
        return null;
    }

    final static Map<EquipmentSlot, Set<Material>> ARMOR_ITEMS = Map.of(
            EquipmentSlot.HEAD, EnumSet.of(
                    Material.LEATHER_HELMET,
                    Material.CHAINMAIL_HELMET,
                    Material.IRON_HELMET,
                    Material.GOLDEN_HELMET,
                    Material.DIAMOND_HELMET,
                    Material.NETHERITE_HELMET,
                    Material.TURTLE_HELMET
            ),
            EquipmentSlot.CHEST, EnumSet.of(
                    Material.LEATHER_CHESTPLATE,
                    Material.CHAINMAIL_CHESTPLATE,
                    Material.IRON_CHESTPLATE,
                    Material.GOLDEN_CHESTPLATE,
                    Material.DIAMOND_CHESTPLATE,
                    Material.NETHERITE_CHESTPLATE,
                    Material.ELYTRA
            ),
            EquipmentSlot.LEGS, EnumSet.of(
                    Material.LEATHER_LEGGINGS,
                    Material.CHAINMAIL_LEGGINGS,
                    Material.IRON_LEGGINGS,
                    Material.GOLDEN_LEGGINGS,
                    Material.DIAMOND_LEGGINGS,
                    Material.NETHERITE_LEGGINGS
            ),
            EquipmentSlot.FEET, EnumSet.of(
                    Material.LEATHER_BOOTS,
                    Material.CHAINMAIL_BOOTS,
                    Material.IRON_BOOTS,
                    Material.GOLDEN_BOOTS,
                    Material.DIAMOND_BOOTS,
                    Material.NETHERITE_BOOTS
            )
    );
}
