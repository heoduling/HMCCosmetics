package com.hibiscusmc.hmccosmetics.listener;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

public class PaperPlayerGameListener implements Listener {

    // Keep the optional event out of the main listener's method signatures on older Paper.
    public static void registerOffhand(Plugin plugin) {
        try {
            Class.forName("io.papermc.paper.event.entity.EntityEquipmentChangedEvent", false, plugin.getClass().getClassLoader());
        } catch (ClassNotFoundException unavailable) {
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(new OffhandListener(), plugin);
    }

    private static final class OffhandListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onSwap(PlayerSwapHandItemsEvent event) {
            Player player = event.getPlayer();
            CosmeticUser user = CosmeticUsers.getUser(player);
            if (user != null && user.getClass() == CosmeticUser.class) user.noteHandSwap(player);
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onEquipmentChange(EntityEquipmentChangedEvent event) {
            if (!(event.getEntity() instanceof Player player)) return;
            var change = event.getEquipmentChanges().get(EquipmentSlot.OFF_HAND);
            if (change == null || !HMCCScheduler.ownsEntity(player) || !player.isOnline()) return;
            CosmeticUser user = CosmeticUsers.getUser(player);
            if (user == null || user.getClass() != CosmeticUser.class || !user.hasCosmeticInSlot(CosmeticSlot.OFFHAND)) return;
            if (change.newItem().getType().isAir()) {
                if (change.oldItem().getType().isAir()) return;
                var main = event.getEquipmentChanges().get(EquipmentSlot.HAND);
                // The existing swap task sends both hands. Do not also send an immediate self update.
                if (main != null && main.oldItem().getType().isAir() && main.newItem().equals(change.oldItem())
                        && player.getInventory().getItemInMainHand().equals(change.oldItem())
                        && user.isRecentHandSwap(player)) return;
                user.onOffhandEmptied(player);
            } else {
                user.onOffhandOccupied(player, change.newItem());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerArmorEquip(PlayerArmorChangeEvent event) {
        CosmeticUser user = CosmeticUsers.getUser(event.getPlayer());
        if (user == null || user.isInWardrobe()) return;

        CosmeticSlot slot = slotTypeToCosmeticType(event.getSlotType());
        if (slot == CosmeticSlot.HELMET && !event.getOldItem().getType().isAir()
                && event.getNewItem().getType().isAir()
                && PlayerGameListener.usesNativeHelmetChange(user)) {
            user.onHelmetRemoved(event.getPlayer());
        } else {
            user.updateCosmetic(slot);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTrack(PlayerTrackEntityEvent event) {
        if (!(event.getEntity() instanceof Player owner)) return;
        CosmeticUser user = CosmeticUsers.getUser(owner);
        if (user == null || !user.needsTrackedEquipment()) return;
        Player viewer = event.getPlayer();
        // The spawn packet must precede equipment. Read the slot on the wearer's region.
        HMCCScheduler.runEntityLater(owner, () -> {
            if (CosmeticUsers.getUser(owner) != user || !user.needsTrackedEquipment()) return;
            if (viewer.isOnline() && owner.getTrackedBy().contains(viewer)) {
                user.sendEmptyEquipment(owner, viewer);
            }
        }, 1);
    }

    private CosmeticSlot slotTypeToCosmeticType(PlayerArmorChangeEvent.SlotType slotType) {
        return switch (slotType) {
            case HEAD -> CosmeticSlot.HELMET;
            case CHEST -> CosmeticSlot.CHESTPLATE;
            case LEGS -> CosmeticSlot.LEGGINGS;
            case FEET -> CosmeticSlot.BOOTS;
        };
    }

}
