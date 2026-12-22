package com.hibiscusmc.hmccosmetics.user;

import com.google.common.collect.ImmutableCollection;
import com.google.common.collect.ImmutableList;
import io.papermc.paper.datacomponent.item.ItemLore;
import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import com.hibiscusmc.hmccosmetics.api.events.*;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.config.WardrobeSettings;
import com.hibiscusmc.hmccosmetics.config.section.Wardrobe;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetics;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import com.hibiscusmc.hmccosmetics.cosmetic.behavior.CosmeticMovementBehavior;
import com.hibiscusmc.hmccosmetics.cosmetic.behavior.CosmeticUpdateBehavior;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticArmorType;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticBackpackType;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticBalloonType;
import com.hibiscusmc.hmccosmetics.database.UserData;
import com.hibiscusmc.hmccosmetics.gui.Menus;
import com.hibiscusmc.hmccosmetics.user.manager.UserBackpackManager;
import com.hibiscusmc.hmccosmetics.user.manager.UserBalloonManager;
import com.hibiscusmc.hmccosmetics.user.manager.UserWardrobeManager;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import com.hibiscusmc.hmccosmetics.util.HMCCInventoryUtils;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import com.hibiscusmc.hmccosmetics.util.packets.HMCCPacketManager;
import lombok.Getter;
import lombok.Setter;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.hibiscuscommons.nms.NMSHandlers;
import me.lojosho.hibiscuscommons.util.InventoryUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.regex.Pattern;

public class CosmeticUser implements CosmeticHolder {
    private static final Pattern NAME_LINE_SEPARATOR = Pattern.compile("(?i)<(?:br|newline)>");
    private static final int NAME_CACHE_SIZE = EquipmentSlot.values().length * 2;
    @Getter
    private final UUID uniqueId;
    @Getter
    private volatile int entityId = -1;
    private volatile HMCCScheduler.TaskHandle tickTask;
    private volatile boolean destroyed;
    private CompletableFuture<Void> shutdownCleanup = CompletableFuture.completedFuture(null);
    // Temporarily unresolved database entries never participate in rendering.
    private final Map<CosmeticSlot, UserData.PendingCosmetic> pendingCosmetics = new ConcurrentHashMap<>();

    @ApiStatus.Internal
    public Map<CosmeticSlot, UserData.PendingCosmetic> getPendingCosmetics() {
        return Map.copyOf(pendingCosmetics);
    }

    @ApiStatus.Internal
    public void clearPendingCosmetics() {
        pendingCosmetics.clear();
    }

    private final Map<CosmeticSlot, Cosmetic> playerCosmetics = new ConcurrentHashMap<>();
    // Owner thread only. A listener can replace a slot with the very same cosmetic and a new dye.
    private long equipmentRevision;
    private volatile long helmetRemovalRevision;
    private volatile long offhandRemovalRevision;
    private int handSwapTick = -2;
    private final Map<CosmeticSlot, Long> slotRevisions = new HashMap<>();
    // Owner-thread state only. Each virtual call consumes its own result before firing events.
    private static final class EquipmentCall {
        final CosmeticSlot slot;
        final boolean removing;
        Cosmetic requested;
        Cosmetic equipped;
        long revision;
        boolean removed;
        boolean refreshed;

        EquipmentCall(CosmeticSlot slot, boolean removing) {
            this.slot = slot;
            this.removing = removing;
        }
    }
    private EquipmentCall pendingCall;
    private Set<CosmeticSlot> changedArmor;

    // At most six detached items, prepared on the wearer owner thread. Never expose stored items.
    private final Map<EquipmentSlot, EquipmentDisplay> equipmentDisplays = new ConcurrentHashMap<>();
    private record EquipmentDisplay(Cosmetic cosmetic, ItemStack item, boolean requireEmpty) {}
    // Separate raw/packet inputs per slot. Entries contain only immutable formatting results.
    private volatile AtomicReferenceArray<FormattedEquipmentName> equipmentNameFormats = new AtomicReferenceArray<>(NAME_CACHE_SIZE);
    private record FormattedEquipmentName(Cosmetic cosmetic, String format, Component name, List<Component> lines) {}
    private volatile AtomicReferenceArray<MergedEquipmentLore> equipmentLore = new AtomicReferenceArray<>(NAME_CACHE_SIZE);
    private record MergedEquipmentLore(Cosmetic cosmetic, String format, List<Component> name,
                                       ItemLore physical, ItemLore template, ItemLore result) {}
    private volatile UserWardrobeManager userWardrobeManager;
    private UserBalloonManager userBalloonManager;
    @Getter @Nullable
    private UserBackpackManager userBackpackManager;

    // Cosmetic Settings/Toggles
    private final List<HiddenReason> hiddenReason = new CopyOnWriteArrayList<>();
    private final Map<CosmeticSlot, Color> colors = new ConcurrentHashMap<>();

    @Getter @Setter
    @ApiStatus.Internal
    private boolean hidingBackpackPose = false; // This is so dumb, but I need to know if a user has their backpack hidden because of their pose. See #214. Probably move over to a better system in the future.

    /**
     * Use {@link #CosmeticUser(UUID)} instead and use {@link #initialize(UserData)} to populate the user with data.
     * @param uuid
     * @param data
     */
    @Deprecated(forRemoval = true, since = "2.7.5")
    public CosmeticUser(UUID uuid, UserData data) {
        this(uuid);
        initialize(data);
    }

    public CosmeticUser(@NotNull UUID uuid) {
        this.uniqueId = uuid;
    }

    /**
     * Initialize the {@link CosmeticUser}.
     * @param userData the associated {@link UserData}
     * @return the {@link CosmeticUser}
     * @apiNote Initialize is called after {@link CosmeticUserProvider#createCosmeticUser(UUID)} so it is possible to
     * populate an extending version of {@link CosmeticUser} with data then override this method to apply your
     * own state.
     */
    public CosmeticUser initialize(final @Nullable UserData userData) {
        if(userData != null) {
            pendingCosmetics.putAll(userData.getPending());
            // Restore the player's choices before equipping can spawn or cache visible cosmetics.
            for (HiddenReason reason : userData.getHiddenReasons()) silentlyAddHideFlag(reason);
            // CosmeticSlot -> Entry<Cosmetic, Integer>
            for(final Map.Entry<CosmeticSlot, Map.Entry<Cosmetic, Integer>> entry : userData.getCosmetics().entrySet()) {
                final Cosmetic cosmetic = entry.getValue().getKey();
                if (!matchesSavedSlot(entry.getKey(), cosmetic)) continue;
                final Integer colorRGBInt = entry.getValue().getValue();

                if (!this.canApplyCosmetic(cosmetic)) {
                    MessagesUtil.sendDebugMessages("Cannot apply cosmetic[id=" + cosmetic.getId() + "]");
                    continue;
                }

                Color color = null;
                if (colorRGBInt != -1) color = Color.fromRGB(colorRGBInt); // -1 is defined as no color; anything else is a color

                this.addCosmetic(cosmetic, color);
            }
            restorePendingCosmetics(() -> true);
            this.applyHiddenState(userData.getHiddenReasons());
        }

        return this;
    }

    /**
     * This method is only called from {@link #initialize(UserData)} and can't be called directly.
     * This is used to help hooking plugins apply custom logic to the user.
     */
    protected boolean applyCosmetic(@NotNull Cosmetic cosmetic, @Nullable Color color) {
        this.addCosmetic(cosmetic, color);
        return true;
    }

    /**
     * This method is only called from {@link #initialize(UserData)} and can't be called directly.
     * This is used to help hooking plugins apply custom logic to the user.
     */
    protected boolean canApplyCosmetic(@NotNull Cosmetic cosmetic) {
        return canEquipCosmetic(cosmetic, false);
    }

    /**
     * This method is only called from {@link #initialize(UserData)} and can't be called directly.
     * This is used to help hooking plugins apply custom logic to the user.
     */
    protected void applyHiddenState(@NotNull List<HiddenReason> hiddenReasons) {
        Player bukkitPlayer = getPlayer();
        if (bukkitPlayer != null && Settings.isDisabledGamemodesEnabled() && Settings.getDisabledGamemodes().contains(bukkitPlayer.getGameMode().toString())) {
            MessagesUtil.sendDebugMessages("Hiding cosmetics due to gamemode");
            hideCosmetics(HiddenReason.GAMEMODE);
        } else if (this.isHidden(HiddenReason.GAMEMODE)) {
            MessagesUtil.sendDebugMessages("Showing cosmetics for gamemode");
            showCosmetics(HiddenReason.GAMEMODE);
        }

        if (bukkitPlayer != null && Settings.getDisabledWorlds().contains(bukkitPlayer.getLocation().getWorld().getName())) {
            MessagesUtil.sendDebugMessages("Hiding Cosmetics due to world");
            hideCosmetics(CosmeticUser.HiddenReason.WORLD);
        } else if (this.isHidden(HiddenReason.WORLD)) {
            MessagesUtil.sendDebugMessages("Showing Cosmetics due to world");
            showCosmetics(HiddenReason.WORLD);
        }

        if (bukkitPlayer != null && bukkitPlayer.hasPotionEffect(PotionEffectType.INVISIBILITY)) {
            hideCosmetics(HiddenReason.POTION);
        }

        if (Settings.isAllPlayersHidden()) {
            hideCosmetics(HiddenReason.DISABLED);
        }

        for (final HiddenReason reason : hiddenReasons) {
            this.silentlyAddHideFlag(reason);
        }
    }

    /**
     * Start ticking against the {@link CosmeticUser}.
     * @implNote The tick-rate is determined by the tick period specified in the configuration, if it is less-than or equal to 0
     * there will be no task created.
     */
    public final void startTicking() {
        int tickPeriod = Settings.getTickPeriod();
        if(tickPeriod <= 0) {
            MessagesUtil.sendDebugMessages("CosmeticUser tick is disabled.");
            return;
        }

        final Entity entity = getEntity();
        if (entity == null) return;
        this.tickTask = HMCCScheduler.runEntityTimer(entity, this::tick, 1, tickPeriod);
    }

    /**
     * Dispatch an operation to happen against this {@link CosmeticUser}
     * at a pre-determined tick-rate.
     * The tick-rate is determined by the tick period specified in the configuration.
     */
    protected void tick() {
        MessagesUtil.sendDebugMessages("Tick[uuid=" + uniqueId + "]", Level.INFO);

        if (Hooks.isInvisible(uniqueId)) {
            this.hideCosmetics(HiddenReason.VANISH);
        } else {
            this.showCosmetics(HiddenReason.VANISH);
        }

        this.updateCosmetic();

        if(isHidden() && !playerCosmetics.isEmpty()) {
            MessagesUtil.sendActionBar(getPlayer(), "hidden-cosmetics");
        }
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        equipmentNameFormats = null;
        equipmentLore = null;
        equipmentDisplays.clear();
        if(this.tickTask != null) this.tickTask.cancel();

        despawnBackpack();
        despawnBalloon();
    }

    public CompletableFuture<Void> destroyForShutdown() {
        forceLeaveWardrobeImmediately();
        if (destroyed) return shutdownCleanup;
        destroyed = true;
        equipmentNameFormats = null;
        equipmentLore = null;
        equipmentDisplays.clear();
        if (tickTask != null) tickTask.cancel();
        UserBalloonManager balloon = userBalloonManager;
        userBalloonManager = null;
        CompletableFuture<Void> balloonCleanup = balloon == null ? CompletableFuture.completedFuture(null)
            : balloon.removeForShutdown();
        shutdownCleanup = balloonCleanup;
        // Old visibility tasks may have been cancelled by disable after a normal wardrobe exit.
        CompletableFuture<Void> visibility = showPlayerForShutdown();
        shutdownCleanup = CompletableFuture.allOf(visibility, balloonCleanup);
        despawnBackpack();
        return shutdownCleanup;
    }

    /** The player is gone; only touch independent entities and surviving packet viewers. */
    public CompletableFuture<Void> destroyForRetirement() {
        if (destroyed) return shutdownCleanup;
        destroyed = true;
        equipmentNameFormats = null;
        equipmentLore = null;
        equipmentDisplays.clear();
        if (tickTask != null) tickTask.cancel();
        userWardrobeManager = null;
        List<CompletableFuture<Void>> cleanup = new ArrayList<>();
        UserBackpackManager backpack = userBackpackManager;
        userBackpackManager = null;
        if (backpack != null) cleanup.add(backpack.removeForRetiredOwner());
        UserBalloonManager balloon = userBalloonManager;
        userBalloonManager = null;
        if (balloon != null) cleanup.add(balloon.removeForShutdown());
        shutdownCleanup = CompletableFuture.allOf(cleanup.toArray(CompletableFuture[]::new));
        return shutdownCleanup;
    }

    @Override
    public @Nullable Cosmetic getCosmetic(@NotNull CosmeticSlot slot) {
        return playerCosmetics.getOrDefault(slot, null);
    }

    @Override
    public @NotNull ImmutableCollection<Cosmetic> getCosmetics() {
        return ImmutableList.copyOf(playerCosmetics.values());
    }

    @Override
    public void addCosmetic(@NotNull Cosmetic cosmetic, @Nullable Color color) {
        EquipmentCall call = pendingCall;
        pendingCall = null;
        boolean matches = call != null && !call.removing && call.slot == cosmetic.getSlot()
                && (call.requested == null || call.requested == cosmetic);
        boolean outer = changedArmor == null;
        if (outer) changedArmor = new LinkedHashSet<>();
        try {
            Cosmetic result = equip(cosmetic, color);
            if (matches && result != null) {
                call.equipped = result;
                call.revision = slotRevisions.getOrDefault(result.getSlot(), 0L);
            }
        } finally {
            try {
                if (outer) finishArmorChanges(matches ? call : null);
            } finally {
                // An override may do unrelated work before delegating to the requested slot.
                if (!matches) pendingCall = call;
            }
        }
    }

    /** Keep the public virtual entry point for custom providers, even when a command needs the result. */
    @ApiStatus.Internal
    public @Nullable Cosmetic tryEquipCosmetic(@NotNull Cosmetic cosmetic, @Nullable Color color) {
        return dispatchEquip(cosmetic.getSlot(), cosmetic, () -> addCosmetic(cosmetic, color)).equipped;
    }

    /** The menu retains its fallback refresh unless this very slot was already dispatched. */
    @ApiStatus.Internal
    public boolean equipFromMenu(@NotNull CosmeticSlot slot, @NotNull Runnable action) {
        return dispatchEquip(slot, null, action).refreshed;
    }

    @ApiStatus.Internal
    public record MenuResult(boolean applied, boolean refreshed) {}

    @ApiStatus.Internal
    public MenuResult applyFromMenu(Cosmetic target, Runnable action) {
        EquipmentCall call = dispatchEquip(target.getSlot(), target, action);
        return new MenuResult(call.equipped == target, call.refreshed);
    }

    @ApiStatus.Internal
    public boolean removeFromMenu(Cosmetic target) {
        if (getCosmetic(target.getSlot()) != target) return false;
        return dispatchRemove(target.getSlot(), () -> removeCosmeticSlot(target));
    }

    private EquipmentCall dispatchEquip(CosmeticSlot slot, Cosmetic requested, Runnable action) {
        EquipmentCall previous = pendingCall;
        EquipmentCall call = new EquipmentCall(slot, false);
        call.requested = requested;
        boolean outer = changedArmor == null;
        if (outer) changedArmor = new LinkedHashSet<>();
        pendingCall = call;
        try {
            action.run();
        } finally {
            pendingCall = null;
            try {
                if (outer) finishArmorChanges(call);
            } finally {
                pendingCall = previous;
            }
        }
        Cosmetic result = call.equipped;
        if (result != null && (getCosmetic(result.getSlot()) != result
                || slotRevisions.getOrDefault(result.getSlot(), 0L) != call.revision)) {
            call.equipped = null;
        }
        return call;
    }

    private boolean removeForReplacement(CosmeticSlot slot) {
        return dispatchRemove(slot, () -> removeCosmeticSlot(slot));
    }

    private boolean dispatchRemove(CosmeticSlot slot, Runnable action) {
        EquipmentCall previous = pendingCall;
        EquipmentCall call = new EquipmentCall(slot, true);
        pendingCall = call;
        try {
            action.run();
            return call.removed && !playerCosmetics.containsKey(slot);
        } finally {
            pendingCall = previous;
        }
    }

    private void finishArmorChanges(EquipmentCall call) {
        Set<CosmeticSlot> slots = changedArmor;
        changedArmor = null;
        // Login initialization publishes the session and refreshes it separately.
        if (slots.isEmpty() || destroyed || CosmeticUsers.getUser(uniqueId) != this) return;
        Player player = getPlayer();
        if (player == null) return;
        if (!HMCCScheduler.ownsEntity(player)) {
            HMCCScheduler.runEntity(player, () -> {
                if (!destroyed && getPlayer() == player && CosmeticUsers.getUser(uniqueId) == this)
                    refreshArmorSlots(slots, null);
            });
        } else {
            refreshArmorSlots(slots, call);
        }
    }

    private void refreshArmorSlots(Set<CosmeticSlot> slots, EquipmentCall call) {
        for (CosmeticSlot slot : slots) {
            if (getCosmetic(slot) instanceof CosmeticArmorType) {
                boolean updated = updateCosmetic(slot);
                if (call != null && slot == call.slot) call.refreshed = updated;
            } else removeArmor(slot);
        }
    }

    private @Nullable Cosmetic equip(Cosmetic cosmetic, Color color) {
        long before = equipmentRevision;
        PlayerCosmeticEquipEvent event = new PlayerCosmeticEquipEvent(this, cosmetic);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return null;
        cosmetic = event.getCosmetic();
        CosmeticSlot slot = cosmetic.getSlot();
        if (slotRevisions.getOrDefault(slot, 0L) > before) return null;
        if (playerCosmetics.containsKey(slot) && !removeForReplacement(slot)) return null;

        playerCosmetics.put(slot, cosmetic);
        long equipped = ++equipmentRevision;
        slotRevisions.put(slot, equipped);
        pendingCosmetics.remove(cosmetic.getSlot());
        if (color != null) colors.put(cosmetic.getSlot(), color);
        if (cosmetic instanceof CosmeticArmorType armorType) {
            changedArmor.add(slot);
            cacheEquipmentDisplay(armorType, armorType.getItem(this));
        }
        MessagesUtil.sendDebugMessages("addPlayerCosmetic[id=" + cosmetic.getId() + "]");
        if (!isHidden()) {
            if (cosmetic.getSlot() == CosmeticSlot.BACKPACK) {
                CosmeticBackpackType backpackType = (CosmeticBackpackType) cosmetic;
                spawnBackpack(backpackType);
                MessagesUtil.sendDebugMessages("addPlayerCosmetic[spawnBackpack,id=" + cosmetic.getId() + "]");
            }
            if (cosmetic.getSlot() == CosmeticSlot.BALLOON) {
                CosmeticBalloonType balloonType = (CosmeticBalloonType) cosmetic;
                spawnBalloon(balloonType);
            }
        }
        // API
        PlayerCosmeticPostEquipEvent postEquipEvent = new PlayerCosmeticPostEquipEvent(this, cosmetic);
        Bukkit.getPluginManager().callEvent(postEquipEvent);
        return slotRevisions.get(slot) == equipped && getCosmetic(slot) == cosmetic ? cosmetic : null;
    }

    /**
     * @deprecated Use {@link #addCosmetic(Cosmetic)} instead
     */
    @Deprecated(since = "2.7.7", forRemoval = true)
    public void addPlayerCosmetic(@NotNull Cosmetic cosmetic) {
        addCosmetic(cosmetic);
    }

    /**
     * @deprecated Use {@link #addCosmetic(Cosmetic, Color)} instead
     */
    @Deprecated(since = "2.7.7", forRemoval = true)
    public void addPlayerCosmetic(@NotNull Cosmetic cosmetic, @Nullable Color color) {
        addCosmetic(cosmetic, color);
    }

    @Override
    public void removeCosmeticSlot(@NotNull CosmeticSlot slot) {
        EquipmentCall call = pendingCall;
        pendingCall = null;
        boolean matches = call != null && call.removing && call.slot == slot;
        try {
            boolean removed = tryRemoveCosmetic(slot);
            if (matches) call.removed = removed;
        } finally {
            if (!matches) pendingCall = call;
        }
    }

    private boolean tryRemoveCosmetic(CosmeticSlot slot) {
        if (!playerCosmetics.containsKey(slot)) {
            return pendingCosmetics.remove(slot) != null;
        }
        long before = equipmentRevision;
        // API
        PlayerCosmeticRemoveEvent event = new PlayerCosmeticRemoveEvent(this, getCosmetic(slot));
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled() || getCosmetic(slot) != event.getCosmetic()
                || slotRevisions.getOrDefault(slot, 0L) > before) return false;
        // Internal
        if (slot == CosmeticSlot.BACKPACK) {
            despawnBackpack();
        }
        if (slot == CosmeticSlot.BALLOON) {
            despawnBalloon();
        }
        colors.remove(slot);
        playerCosmetics.remove(slot);
        long removed = ++equipmentRevision;
        slotRevisions.put(slot, removed);
        clearEquipmentNameFormats();
        EquipmentSlot equipmentSlot = HMCCInventoryUtils.getEquipmentSlot(slot);
        if (equipmentSlot != null) equipmentDisplays.remove(equipmentSlot);
        if (changedArmor == null) removeArmor(slot);
        else if (equipmentSlot != null) changedArmor.add(slot);
        return slotRevisions.get(slot) == removed && !playerCosmetics.containsKey(slot);
    }

    @Override
    public boolean hasCosmeticInSlot(@NotNull CosmeticSlot slot) {
        return playerCosmetics.containsKey(slot);
    }

    public @NotNull Set<CosmeticSlot> getSlotsWithCosmetics() {
        return Set.copyOf(playerCosmetics.keySet());
    }

    /** Reloading settings does not restart the task belonging to this session. */
    @ApiStatus.Internal
    public boolean needsTrackedHelmet() {
        return tickTask == null && !destroyed && equipmentDisplays.containsKey(EquipmentSlot.HEAD);
    }

    @ApiStatus.Internal
    public boolean needsTrackedEquipment() {
        return tickTask == null && !destroyed && !equipmentDisplays.isEmpty();
    }

    @ApiStatus.Internal
    public void scheduleClickRefresh(Player player, CosmeticSlot slot) {
        // The packet listener can run off-region. Only read inventory in the owner's callback.
        long before = slot == CosmeticSlot.OFFHAND ? offhandRemovalRevision : helmetRemovalRevision;
        HMCCScheduler.runEntityLater(player, () -> {
            if (CosmeticUsers.getUser(player) != this) return;
            if (slot == CosmeticSlot.HELMET && before != helmetRemovalRevision
                    && player.getInventory().getItem(EquipmentSlot.HEAD).getType().isAir()) return;
            if (slot == CosmeticSlot.OFFHAND && before != offhandRemovalRevision
                    && player.getInventory().getItem(EquipmentSlot.OFF_HAND).getType().isAir()) return;
            updateCosmetic(slot);
        }, 1);
    }

    @ApiStatus.Internal
    public void noteHandSwap(Player owner) {
        handSwapTick = owner.getTicksLived();
    }

    @ApiStatus.Internal
    public boolean isRecentHandSwap(Player owner) {
        int elapsed = owner.getTicksLived() - handSwapTick;
        return elapsed == 0 || elapsed == 1;
    }

    private CosmeticArmorType offhandDisplay(Player owner) {
        if (destroyed || isHidden() || isInWardrobe() || getPlayer() != owner
                || (changedArmor != null && changedArmor.contains(CosmeticSlot.OFFHAND))) return null;
        Cosmetic cosmetic = getCosmetic(CosmeticSlot.OFFHAND);
        return cosmetic != null && cosmetic.getClass() == CosmeticArmorType.class ? (CosmeticArmorType) cosmetic : null;
    }

    @ApiStatus.Internal
    public void onOffhandOccupied(Player owner, ItemStack actual) {
        if (Settings.getSlotOption(EquipmentSlot.OFF_HAND).isRequireEmpty()) return;
        CosmeticArmorType cosmetic = offhandDisplay(owner);
        if (cosmetic == null || !owner.getInventory().getItemInOffHand().equals(actual)) return;
        // The server is about to broadcast this change. Only replace the observer snapshot.
        ItemStack item = cosmetic.getItem(this);
        if (getCosmetic(CosmeticSlot.OFFHAND) == cosmetic) cacheEquipmentDisplay(cosmetic, item);
    }

    @ApiStatus.Internal
    public void onOffhandEmptied(Player owner) {
        CosmeticArmorType cosmetic = offhandDisplay(owner);
        if (cosmetic == null || !owner.getInventory().getItemInOffHand().getType().isAir()) return;
        // Rebuild even an existing snapshot: its lore may still describe the consumed item.
        EquipmentDisplay before = equipmentDisplays.get(EquipmentSlot.OFF_HAND);
        cosmetic.dispatchUpdate(this, owner);
        EquipmentDisplay after = equipmentDisplays.get(EquipmentSlot.OFF_HAND);
        if (after != null && after != before && after.cosmetic() == cosmetic
                && getCosmetic(CosmeticSlot.OFFHAND) == cosmetic) offhandRemovalRevision++;
    }

    @ApiStatus.Internal
    public void onHelmetRemoved(Player owner) {
        Cosmetic helmet = getCosmetic(CosmeticSlot.HELMET);
        if (helmet == null) return;
        if (helmet.getClass() != CosmeticArmorType.class) {
            updateCosmetic(CosmeticSlot.HELMET);
            return;
        }
        if (changedArmor != null && changedArmor.contains(CosmeticSlot.HELMET)) return;
        // Paper broadcasts the change to trackers immediately after this event.
        ((CosmeticArmorType) helmet).dispatchUpdate(this, owner);
        helmetRemovalRevision++;
    }

    @Override
    public boolean updateCosmetic(@NotNull CosmeticSlot slot) {
        if (slot == null) return false;
        final Cosmetic cosmetic = playerCosmetics.get(slot);
        if(cosmetic == null) {
            return false;
        }

        if(!(cosmetic instanceof CosmeticUpdateBehavior behavior)) {
            MessagesUtil.sendDebugMessages("Attempted to update cosmetic that does not implement CosmeticUpdateBehavior");
            return false;
        }

        // An API listener may also request a refresh while a replacement is still in progress.
        if (changedArmor != null && changedArmor.contains(slot)) return true;
        behavior.dispatchUpdate(this);
        return true;
    }

    @Override
    public boolean updateMovementCosmetic(@NotNull CosmeticSlot slot, @NotNull final Location from, @NotNull final Location to) {
        final Cosmetic cosmetic = playerCosmetics.get(slot);
        if(cosmetic == null) {
            return false;
        }

        if(!(cosmetic instanceof CosmeticMovementBehavior behavior)) {
            MessagesUtil.sendDebugMessages("Attempted to update cosmetic that does not implement CosmeticMovementBehavior");
            return false;
        }

        behavior.dispatchMove(this, from, to);
        return true;
    }

    public boolean updateCosmetic(@NotNull final Cosmetic cosmetic) {
        return updateCosmetic(cosmetic.getSlot());
    }

    // A changed definition is not permission to migrate an item over another saved slot.
    private boolean matchesSavedSlot(CosmeticSlot slot, Cosmetic cosmetic) {
        if (cosmetic.getSlot() == slot) return true;
        HMCCosmeticsPlugin.getInstance().getLogger().warning("Skipping cosmetic " + cosmetic.getId()
                + " for " + uniqueId + " because its slot changed from " + slot + " to " + cosmetic.getSlot());
        return false;
    }

    private boolean restorePendingCosmetics(BooleanSupplier current) {
        boolean changed = false;
        for (var entry : pendingCosmetics.entrySet()) {
            CosmeticSlot slot = entry.getKey();
            var pending = entry.getValue();
            Cosmetic next = Cosmetics.getCosmetic(pending.id());
            if (!current.getAsBoolean() || destroyed) return changed;
            if (next == null && !Cosmetics.isDefinitionRemoved(pending.id())) continue;
            if (next == null || !matchesSavedSlot(slot, next) || hasCosmeticInSlot(slot)) {
                pendingCosmetics.remove(slot, pending);
                continue;
            }
            if (!canEquipCosmetic(next, true) || !canApplyCosmetic(next)) continue;
            if (!current.getAsBoolean() || pendingCosmetics.get(slot) != pending) continue;
            addCosmetic(next, pending.color() == -1 ? null : Color.fromRGB(pending.color()));
            changed |= getCosmetic(slot) == next;
        }
        return changed;
    }

    @ApiStatus.Internal
    public void refreshArmorDefinitions(BooleanSupplier current) {
        if (destroyed) return;
        Player player = getPlayer();
        if (player == null) return;
        Runnable refresh = () -> {
            if (!current.getAsBoolean() || destroyed || !player.isOnline()
                    || getPlayer() != player || CosmeticUsers.getUser(player) != this) return;
            if (!reconcileEnvironment(player, current, true)) return;
            if (getClass() != CosmeticUser.class || (playerCosmetics.isEmpty() && pendingCosmetics.isEmpty())) {
                reconcileEnvironment(player, current, false);
                return;
            }
            boolean changed = restorePendingCosmetics(current);
            for (Cosmetic old : List.copyOf(playerCosmetics.values())) {
                if (old.getClass() != CosmeticArmorType.class || !((CosmeticArmorType) old).isConfigured()) continue;
                CosmeticSlot slot = old.getSlot();
                Cosmetic next = Cosmetics.getCosmetic(old.getId());
                if (!current.getAsBoolean() || destroyed) return;
                if (playerCosmetics.get(slot) != old) continue;
                if (next == old) {
                    // A retained definition may still have a new require-empty rule.
                    EquipmentSlot equipmentSlot = ((CosmeticArmorType) old).getEquipSlot();
                    EquipmentDisplay display = equipmentDisplays.get(equipmentSlot);
                    changed |= display == null || display.requireEmpty() != Settings.getSlotOption(equipmentSlot).isRequireEmpty();
                    continue;
                }
                if (next == null || !matchesSavedSlot(slot, next)) {
                    removeCosmeticSlot(slot);
                    changed |= !hasCosmeticInSlot(slot);
                } else if (next.getClass() == CosmeticArmorType.class && playerCosmetics.replace(slot, old, next)) {
                    // Visible slots consume the previous snapshot in the batched refresh below.
                    if (isHidden() || isInWardrobe()) equipmentDisplays.remove(((CosmeticArmorType) old).getEquipSlot());
                    changed = true;
                }
            }
            // Rebind while still hidden. Revealing the last reason already sends the final equipment.
            boolean hiddenBeforeRelease = isHidden();
            if (!current.getAsBoolean() || destroyed || !reconcileEnvironment(player, current, false)) return;
            if (changed && !isHidden() && !isInWardrobe()) {
                if (!hiddenBeforeRelease) updateCosmetic(true, false);
                player.updateInventory();
            }
        };
        if (HMCCScheduler.ownsEntity(player)) refresh.run();
        else HMCCScheduler.runEntity(player, refresh);
    }

    public void updateCosmetic() {
        updateCosmetic(false, false);
    }

    private void updateCosmetic(boolean armorOnly, boolean prepareOnly) {
        MessagesUtil.sendDebugMessages("updateCosmetic (All) - start");
        final HashMap<EquipmentSlot, ItemStack> items = new HashMap<>();

        for(final Cosmetic cosmetic : playerCosmetics.values()) {
            if(!(cosmetic instanceof CosmeticUpdateBehavior behavior)) {
                continue;
            }

            // defers item updates to end of operation
            if(cosmetic instanceof CosmeticArmorType armorType) {
                if (!prepareOnly && isInWardrobe()) return;
                if (!(getEntity() instanceof HumanEntity humanEntity)) return;

                boolean requireEmpty = Settings.getSlotOption(armorType.getEquipSlot()).isRequireEmpty();
                ItemStack equipped = humanEntity.getInventory().getItem(armorType.getEquipSlot());
                boolean isAir = equipped.getType().isAir();
                MessagesUtil.sendDebugMessages("updateCosmetic (All) - " + armorType.getId() + " - " + requireEmpty + " - " + isAir);
                if (requireEmpty && !isAir) {
                    // Ordinary equipment changes already send the real stack. A rule change does not.
                    EquipmentDisplay previous = equipmentDisplays.remove(armorType.getEquipSlot());
                    if (previous != null && !previous.requireEmpty()) {
                        items.put(armorType.getEquipSlot(), equipped.clone());
                    }
                    continue;
                }

                // Preserve virtual item builders for custom users and cosmetics.
                ItemStack item = getClass() == CosmeticUser.class && armorType.getClass() == CosmeticArmorType.class
                        ? armorType.getUpdateItem(this) : armorType.getItem(this);
                cacheEquipmentDisplay(armorType, item);
                items.put(HMCCInventoryUtils.getEquipmentSlot(armorType.getSlot()), item);
            } else if (!armorOnly) {
                behavior.dispatchUpdate(this);
            }
        }

        final Entity entity = this.getEntity();
        if(!prepareOnly && !items.isEmpty() && entity != null) {
            List<Player> viewers = HMCCPacketManager.getViewers(entity.getLocation());
            // Leaving spectator fires the show event before ordinary viewers receive the entity spawn.
            if (entity instanceof Player owner && owner.getGameMode() == GameMode.SPECTATOR && needsTrackedEquipment()
                    && me.lojosho.hibiscuscommons.HibiscusCommonsPlugin.isOnPaper()) {
                Set<Player> tracking = owner.getTrackedBy();
                viewers.removeIf(viewer -> viewer != owner && !tracking.contains(viewer));
            }
            HMCCPacketManager.sendPacket(
                    NMSHandlers.getHandler().getPacketBuilder().buildEntityEquipmentSlotUpdatePacket(entity.getEntityId(), items),
                    viewers
            );
            MessagesUtil.sendDebugMessages("updateCosmetic (All) - end - " + items.size());
        }
    }

    public ItemStack getUserCosmeticItem(@NotNull CosmeticSlot slot) {
        Cosmetic cosmetic = getCosmetic(slot);
        if (cosmetic == null) return new ItemStack(Material.AIR);
        return getUserCosmeticItem(cosmetic);
    }

    @ApiStatus.Internal
    public List<Component> formatEquipmentName(CosmeticArmorType cosmetic, String format, Component name, boolean packetDisplay) {
        AtomicReferenceArray<FormattedEquipmentName> cache = destroyed ? null : equipmentNameFormats;
        int index = cosmetic.getEquipSlot().ordinal() * 2 + (packetDisplay ? 1 : 0);
        FormattedEquipmentName cached = cache == null ? null : cache.get(index);
        if (cached != null && cached.cosmetic() == cosmetic && cached.format().equals(format) && cached.name().equals(name)) {
            return cached.lines();
        }
        List<Component> lines = new ArrayList<>();
        for (String line : NAME_LINE_SEPARATOR.split(format, -1)) {
            lines.add(MiniMessage.miniMessage()
                    .deserialize(line, Placeholder.component("equipment_name", name))
                    .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        }
        List<Component> result = List.copyOf(lines);
        if (cache != null) cache.set(index, new FormattedEquipmentName(cosmetic, format, name, result));
        return result;
    }

    /** Swapping the array also discards writes from formatting calls started before invalidation. */
    @ApiStatus.Internal
    public void clearEquipmentNameFormats() {
        equipmentNameFormats = destroyed ? null : new AtomicReferenceArray<>(NAME_CACHE_SIZE);
        equipmentLore = destroyed ? null : new AtomicReferenceArray<>(NAME_CACHE_SIZE);
    }

    /** Immutable data components avoid converting unchanged native lore on every refresh. */
    @ApiStatus.Internal
    public ItemLore mergeEquipmentLore(CosmeticArmorType cosmetic, String format, List<Component> name,
                                       @Nullable ItemLore physical, @Nullable ItemLore template, boolean packetDisplay) {
        AtomicReferenceArray<MergedEquipmentLore> cache = destroyed ? null : equipmentLore;
        int index = cosmetic.getEquipSlot().ordinal() * 2 + (packetDisplay ? 1 : 0);
        MergedEquipmentLore cached = cache == null ? null : cache.get(index);
        if (cached != null && cached.cosmetic() == cosmetic && cached.format().equals(format)
                && cached.name().equals(name)
                && (packetDisplay ? PacketLoreComparison.same(cached.physical(), physical)
                                  : Objects.equals(cached.physical(), physical))
                && Objects.equals(cached.template(), template)) {
            return cached.result();
        }
        List<Component> lines = new ArrayList<>(name);
        if (physical != null) lines.addAll(physical.lines());
        if (template != null) lines.addAll(template.lines());
        ItemLore result = ItemLore.lore(lines);
        if (cache != null) cache.set(index, new MergedEquipmentLore(cosmetic, format, name, physical, template, result));
        return result;
    }

    /** Called on the wearer owner thread before sending an equipment update. */
    @ApiStatus.Internal
    public void cacheEquipmentDisplay(@NotNull CosmeticArmorType cosmetic, @Nullable ItemStack item) {
        EquipmentSlot slot = cosmetic.getEquipSlot();
        if (destroyed || isHidden() || item == null) {
            equipmentDisplays.remove(slot);
            return;
        }
        equipmentDisplays.put(slot, new EquipmentDisplay(cosmetic, item.clone(),
                Settings.getSlotOption(slot).isRequireEmpty()));
    }

    /** Network readers only inspect detached snapshots and concurrent cosmetic state. */
    @ApiStatus.Internal
    public @Nullable ItemStack getEquipmentDisplay(@NotNull EquipmentSlot slot, @NotNull ItemStack incoming) {
        if (destroyed || isHidden() || isInWardrobe() || slot == EquipmentSlot.HAND) return null;
        EquipmentDisplay display = equipmentDisplays.get(slot);
        if (display == null || getCosmetic(display.cosmetic().getSlot()) != display.cosmetic()) return null;
        if (display.requireEmpty() && !incoming.getType().isAir()
                && !HMCCInventoryUtils.isCosmeticItem(incoming)) return null;
        return display.item().clone();
    }

    public ItemStack getUserCosmeticItem(@NotNull Cosmetic cosmetic) {
        return getUserCosmeticItemForDisplay(cosmetic, null);
    }

    /**
     * Uses an outbound equipment copy to retain display processing done by earlier packet handlers.
     * The supplied copy is only read; neither it nor the player's equipment is modified.
     */
    public ItemStack getUserCosmeticItemForDisplay(@NotNull Cosmetic cosmetic, @Nullable ItemStack equipmentDisplay) {
        ItemStack item = null;
        if (!hiddenReason.isEmpty()) {
            if (cosmetic instanceof CosmeticBackpackType || cosmetic instanceof CosmeticBalloonType) return new ItemStack(Material.AIR);
            if (equipmentDisplay != null) return equipmentDisplay.clone();
            return getPlayer().getInventory().getItem(HMCCInventoryUtils.getEquipmentSlot(cosmetic.getSlot()));
        }
        if (cosmetic instanceof CosmeticArmorType armorType) {
            item = getUserCosmeticItem(cosmetic, cosmetic.getItem());
            if (equipmentDisplay != null) return armorType.getItem(this, item, equipmentDisplay);
            return armorType.getItem(this, item);
        }
        if (cosmetic instanceof CosmeticBackpackType) {
            item = cosmetic.getItem();
        }
        if (cosmetic instanceof CosmeticBalloonType) {
            if (cosmetic.getItem() == null) {
                item = new ItemStack(Material.LEATHER_HORSE_ARMOR);
            } else {
                item = cosmetic.getItem();
            }
        }
        return getUserCosmeticItem(cosmetic, item);
    }

    @SuppressWarnings("deprecation")
    public @NotNull ItemStack getUserCosmeticItem(@NotNull Cosmetic cosmetic, @Nullable ItemStack item) {
        if (item == null) {
            //MessagesUtil.sendDebugMessages("GetUserCosemticUser Item is null");
            return new ItemStack(Material.AIR);
        }
        // Cosmetic templates (including first-person backpack items) are shared and must not be mutated.
        item = item.clone();
        if (item.hasItemMeta()) {
            ItemMeta itemMeta = item.getItemMeta();

            if (item.getType() == Material.PLAYER_HEAD) {
                SkullMeta skullMeta = (SkullMeta) itemMeta;
                if (skullMeta.getPersistentDataContainer().has(InventoryUtils.getSkullOwner(), PersistentDataType.STRING)) {
                    String owner = skullMeta.getPersistentDataContainer().get(InventoryUtils.getSkullOwner(), PersistentDataType.STRING);

                    owner = Hooks.processPlaceholders(getPlayer(), owner);

                    skullMeta.setOwningPlayer(Bukkit.getOfflinePlayer(owner));
                    //skullMeta.getPersistentDataContainer().remove(InventoryUtils.getSkullOwner()); // Don't really need this?
                }
                if (skullMeta.getPersistentDataContainer().has(InventoryUtils.getSkullTexture(), PersistentDataType.STRING)) {
                    String texture = skullMeta.getPersistentDataContainer().get(InventoryUtils.getSkullTexture(), PersistentDataType.STRING);

                    texture = Hooks.processPlaceholders(getPlayer(), texture);

                    Bukkit.getUnsafe().modifyItemStack(item, "{SkullOwner:{Id:[I;0,0,0,0],Properties:{textures:[{Value:\""
                            + texture + "\"}]}}}");
                    //skullMeta.getPersistentDataContainer().remove(InventoryUtils.getSkullTexture()); // Don't really need this?
                }

                itemMeta = skullMeta;
            }

            if (Settings.isItemProcessingDisplayName()) {
                if (itemMeta.hasDisplayName()) {
                    String displayName = itemMeta.getDisplayName();
                    itemMeta.setDisplayName(Hooks.processPlaceholders(getPlayer(), displayName));
                }
            }
            if (Settings.isItemProcessingLore()) {
                List<String> processedLore = new ArrayList<>();
                if (itemMeta.hasLore()) {
                    for (String loreLine : itemMeta.getLore()) {
                        processedLore.add(Hooks.processPlaceholders(getPlayer(), loreLine));
                    }
                }
                itemMeta.setLore(processedLore);
            }


            itemMeta.getPersistentDataContainer().set(HMCCInventoryUtils.getCosmeticKey(), PersistentDataType.STRING, cosmetic.getId());
            itemMeta.getPersistentDataContainer().set(InventoryUtils.getOwnerKey(), PersistentDataType.STRING, getEntity().getUniqueId().toString());

            item.setItemMeta(itemMeta);

            if (colors.containsKey(cosmetic.getSlot())) {
                Color color = colors.get(cosmetic.getSlot());
                item = NMSHandlers.getHandler().getUtilHandler().setColor(item, color);
            }
        }
        return item;
    }

    public @Nullable UserBalloonManager getBalloonManager() {
        return this.userBalloonManager;
    }

    public @Nullable UserWardrobeManager getWardrobeManager() {
        return userWardrobeManager;
    }

    /**
     * Use {@link #enterWardrobe(Wardrobe, boolean)} instead.
     * @param ignoreDistance
     * @param wardrobe
     */
    @Deprecated(forRemoval = true, since = "2.7.5")
    public void enterWardrobe(boolean ignoreDistance, @NotNull Wardrobe wardrobe) {
        enterWardrobe(wardrobe, ignoreDistance);
    }

    /**
     * This method is used to enter a wardrobe. You can listen to the {@link PlayerWardrobeEnterEvent} to cancel the event or modify any data.
     * @param wardrobe The wardrobe to enter. Use {@link WardrobeSettings#getWardrobe(String)} to get pre-existing wardrobe or use your own by {@link Wardrobe}.
     * @param ignoreDistance If true, the player can enter the wardrobe from any distance. If false, the player must be within the distance set in the wardrobe (If wardrobe has a distance of 0 or lower, the player can enter from any distance).
     */
    public void enterWardrobe(@NotNull Wardrobe wardrobe, boolean ignoreDistance) {
        if (wardrobe.hasPermission() && !getPlayer().hasPermission(wardrobe.getPermission())) {
            MessagesUtil.sendMessage(getPlayer(), "no-permission");
            return;
        }
        if (!wardrobe.canEnter(this) && !ignoreDistance) {
            MessagesUtil.sendMessage(getPlayer(), "not-near-wardrobe");
            return;
        }
        if (!wardrobe.getLocation().hasAllLocations()) {
            MessagesUtil.sendMessage(getPlayer(), "wardrobe-not-setup");
            return;
        }
        PlayerWardrobeEnterEvent event = new PlayerWardrobeEnterEvent(this, wardrobe);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return;
        }
        wardrobe = event.getWardrobe();

        if (userWardrobeManager == null) {
            userWardrobeManager = new UserWardrobeManager(this, wardrobe);
            userWardrobeManager.start();
        }
    }

    /**
     * Use {@link #leaveWardrobe(boolean)} instead.
     */
    @Deprecated(forRemoval = true, since = "2.7.5")
    public void leaveWardrobe() {
        leaveWardrobe(false);
    }

    /**
     * Causes the player to leave the wardrobe. If a player is not in the wardrobe, this will do nothing, use (@{@link #isInWardrobe()} to check if they are).
     * @param ejected If true, the player was ejected from the wardrobe (Skips transition). If false, the player left the wardrobe normally.
     */
    public void leaveWardrobe(boolean ejected) {
        UserWardrobeManager userWardrobe = getWardrobeManager();
        if (userWardrobe == null) return;

        if (userWardrobe.getWardrobeStatus() != UserWardrobeManager.WardrobeStatus.RUNNING) return;
        PlayerWardrobeLeaveEvent event = new PlayerWardrobeLeaveEvent(this, userWardrobe);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        MessagesUtil.sendDebugMessages("Leaving Wardrobe");

        userWardrobe.setWardrobeStatus(UserWardrobeManager.WardrobeStatus.STOPPING);
        userWardrobe.setLastOpenMenu(Menus.getDefaultMenu());

        if (WardrobeSettings.isEnabledTransition() && !ejected) {
            MessagesUtil.sendTitle(
                    getPlayer(),
                    WardrobeSettings.getTransitionText(),
                    WardrobeSettings.getTransitionFadeIn(),
                    WardrobeSettings.getTransitionStay(),
                    WardrobeSettings.getTransitionFadeOut()
            );
            userWardrobe.setTransitionTask(HMCCScheduler.runEntityLater(getEntity(), () -> {
                if (userWardrobeManager != userWardrobe
                    || userWardrobe.getWardrobeStatus() != UserWardrobeManager.WardrobeStatus.STOPPING) return;
                userWardrobe.end();
                if (userWardrobeManager == userWardrobe) userWardrobeManager = null;
            }, WardrobeSettings.getTransitionDelay()));
        } else {
            userWardrobe.end();
            if (userWardrobeManager == userWardrobe) userWardrobeManager = null;
        }
    }

    @ApiStatus.Internal
    public void finishWardrobeDisplay(UserWardrobeManager manager) {
        if (userWardrobeManager != manager) return;
        // Prepare snapshots while still hidden. The normal tracking packet carries them to viewers.
        try {
            if (!destroyed && !isHidden()) updateCosmetic(true, true);
        } finally {
            if (userWardrobeManager == manager) userWardrobeManager = null;
        }
        // Vanilla tracking omits empty slots. Recheck them after showPlayer has run on viewers.
        Player player = getPlayer();
        if (player == null || destroyed || isHidden()) return;
        for (EquipmentSlot slot : equipmentDisplays.keySet()) {
            if (player.getInventory().getItem(slot).getType().isAir()) {
                HMCCScheduler.runEntityLater(player, () -> sendEmptyEquipment(player, null), 2);
                break;
            }
        }
    }

    /** Vanilla omits empty equipment from spawn. Wardrobe exit refreshes all viewers. */
    @ApiStatus.Internal
    public void sendEmptyEquipment(Player player, @Nullable Player viewer) {
        if (destroyed || isHidden() || isInWardrobe() || !player.isOnline()
                || getPlayer() != player || CosmeticUsers.getUser(player) != this) return;
        Map<EquipmentSlot, ItemStack> items = new HashMap<>();
        for (EquipmentSlot slot : equipmentDisplays.keySet()) {
            ItemStack actual = player.getInventory().getItem(slot);
            if (!actual.getType().isAir()) continue;
            ItemStack display = getEquipmentDisplay(slot, actual);
            if (display != null) items.put(slot, display);
        }
        if (!items.isEmpty()) {
            HMCCPacketManager.sendPacket(
                    NMSHandlers.getHandler().getPacketBuilder().buildEntityEquipmentSlotUpdatePacket(player.getEntityId(), items),
                    viewer == null ? HMCCPacketManager.getViewers(player.getLocation()) : List.of(viewer));
        }
    }

    /** Bypass the normal RUNNING-only exit for unload or disconnect cleanup. */
    public void forceLeaveWardrobeImmediately() {
        UserWardrobeManager manager = userWardrobeManager;
        if (manager == null) return;
        manager.endImmediately();
        if (userWardrobeManager == manager) userWardrobeManager = null;
    }

    /**
     * This checks if the player is in a wardrobe. If they are, it will return true, else false. See {@link #getWardrobeManager()} to get the wardrobe manager.
     * @return If the player is in a wardrobe.
     */
    public boolean isInWardrobe() {
        return userWardrobeManager != null;
    }

    public void spawnBackpack(CosmeticBackpackType cosmeticBackpackType) {
        if (this.userBackpackManager != null) return;
        if (this.hidingBackpackPose) return;
        if (!cosmeticBackpackType.isScaleCompatible(this)) return;
        this.userBackpackManager = new UserBackpackManager(this);
        userBackpackManager.spawnBackpack(cosmeticBackpackType);
    }

    public void refreshEntityId(@NotNull Player player) {
        this.entityId = player.getEntityId();
    }

    public void despawnBackpack() {
        if (userBackpackManager == null) return;
        userBackpackManager.despawnBackpack();
        userBackpackManager = null;
    }

    public boolean isBackpackSpawned() {
        return this.userBackpackManager != null;
    }

    public boolean isBalloonSpawned() {
        return this.userBalloonManager != null;
    }

    public void spawnBalloon(CosmeticBalloonType cosmeticBalloonType) {
        if (this.userBalloonManager != null) return;

        org.bukkit.entity.Entity entity = getEntity();

        UserBalloonManager userBalloonManager1 = new UserBalloonManager(this, entity.getLocation());
        HMCCScheduler.teleportAsync(userBalloonManager1.getModelEntity(), entity.getLocation().clone().add(cosmeticBalloonType.getScaledBalloonOffset(this)));

        userBalloonManager1.spawnModel(cosmeticBalloonType, getCosmeticColor(cosmeticBalloonType.getSlot()));
        userBalloonManager1.addPlayerToModel(this, cosmeticBalloonType, getCosmeticColor(cosmeticBalloonType.getSlot()));

        this.userBalloonManager = userBalloonManager1;
    }

    public void despawnBalloon() {
        if (this.userBalloonManager == null) return;
        this.userBalloonManager.remove();
        this.userBalloonManager = null;
    }

    public void respawnBackpack() {
        if (!hasCosmeticInSlot(CosmeticSlot.BACKPACK)) return;
        final Cosmetic cosmetic = getCosmetic(CosmeticSlot.BACKPACK);
        despawnBackpack();
        if (!hiddenReason.isEmpty()) return;
        spawnBackpack((CosmeticBackpackType) cosmetic);
        MessagesUtil.sendDebugMessages("Respawned Backpack for " + getEntity().getName());
    }

    public void respawnBalloon() {
        if (!hasCosmeticInSlot(CosmeticSlot.BALLOON)) return;
        final Cosmetic cosmetic = getCosmetic(CosmeticSlot.BALLOON);
        despawnBalloon();
        if (!hiddenReason.isEmpty()) return;
        spawnBalloon((CosmeticBalloonType) cosmetic);
        MessagesUtil.sendDebugMessages("Respawned Balloon for " + getEntity().getName());
    }

    public void removeArmor(CosmeticSlot slot) {
        EquipmentSlot equipmentSlot = HMCCInventoryUtils.getEquipmentSlot(slot);
        if (equipmentSlot == null) return;
        if (getPlayer() != null) {
            HMCCPacketManager.equipmentSlotUpdate(getEntity().getEntityId(), equipmentSlot, getPlayer().getInventory().getItem(equipmentSlot), HMCCPacketManager.getViewers(getEntity().getLocation()));
        } else {
            HMCCPacketManager.equipmentSlotUpdate(getEntity().getEntityId(), this, slot, HMCCPacketManager.getViewers(getEntity().getLocation()));
        }
    }

    /**
     * This returns the player associated with the user. Some users may not have a player attached, ie, they are npcs
     * wearing cosmetics through an addon. If you need to get locations, use getEntity instead.
     * @return Player
     */
    @Nullable
    public Player getPlayer() {
        return Bukkit.getPlayer(uniqueId);
    }

    /**
     * This gets the entity associated with the user.
     * @return Entity
     */
    public Entity getEntity() {
        return getPlayer();
    }

    /** An open dye window must not undo a later edit, even a remove and re-equip of the same item. */
    @ApiStatus.Internal
    public BooleanSupplier unchangedDyeSlot(CosmeticSlot slot) {
        Player owner = getPlayer();
        if (owner == null || !HMCCScheduler.ownsEntity(owner)) return () -> false;
        long revision = slotRevisions.getOrDefault(slot, 0L);
        Cosmetic worn = getCosmetic(slot);
        Color color = getCosmeticColor(slot);
        return () -> {
            if (revision != slotRevisions.getOrDefault(slot, 0L) || !Objects.equals(color, getCosmeticColor(slot))) return false;
            Cosmetic now = getCosmetic(slot);
            if (now == worn) return true;
            // A reload may rebind an unchanged slot to a new instance of the same definition.
            Cosmetic current = worn == null ? null : worn.currentDyeDefinition();
            return current != null && now != null && current == now.currentDyeDefinition();
        };
    }

    public Color getCosmeticColor(CosmeticSlot slot) {
        return colors.get(slot);
    }

    public List<CosmeticSlot> getDyeableSlots() {
        ArrayList<CosmeticSlot> dyeableSlots = new ArrayList<>();

        for (Cosmetic cosmetic : playerCosmetics.values()) {
            Cosmetic current = cosmetic.currentDyeDefinition();
            if (current != null && current.isDyeable()) dyeableSlots.add(cosmetic.getSlot());
        }

        return dyeableSlots;
    }

    @Override
    public boolean canEquipCosmetic(@NotNull Cosmetic cosmetic, boolean ignoreWardrobe) {
        if (!cosmetic.requiresPermission()) return true;
        if (isInWardrobe() && !ignoreWardrobe) {
            if (WardrobeSettings.isTryCosmeticsInWardrobe() && userWardrobeManager.getWardrobeStatus().equals(UserWardrobeManager.WardrobeStatus.RUNNING)) return true;
        }
        final Player player = getPlayer();
        if (player != null) return player.hasPermission(cosmetic.getPermission());
        // This sucks, but basically if we can find a player, use that. If not, try to find the entity. If it can't find the entity, just return false.
        final Entity entity = getEntity();
        if (entity != null) return entity.hasPermission(cosmetic.getPermission());
        return false;
    }

    public void hidePlayer() {
        Player player = getPlayer();
        if (player == null) return;
        for (final Player p : Bukkit.getOnlinePlayers()) {
            HMCCScheduler.runEntity(p, () -> p.hidePlayer(HMCCosmeticsPlugin.getInstance(), player));
            HMCCScheduler.runEntity(player, () -> player.hidePlayer(HMCCosmeticsPlugin.getInstance(), p));
        }
    }

    public void showPlayer() {
        Player player = getPlayer();
        if (player == null) return;
        for (final Player p : Bukkit.getOnlinePlayers()) {
            if (HMCCosmeticsPlugin.getInstance().isAcceptingWork()) {
                HMCCScheduler.runEntity(p, () -> p.showPlayer(HMCCosmeticsPlugin.getInstance(), player));
                HMCCScheduler.runEntity(player, () -> player.showPlayer(HMCCosmeticsPlugin.getInstance(), p));
            } else {
                HMCCScheduler.runEntityCleanup(p, () -> p.showPlayer(HMCCosmeticsPlugin.getInstance(), player));
                HMCCScheduler.runEntityCleanup(player, () -> player.showPlayer(HMCCosmeticsPlugin.getInstance(), p));
            }
        }
    }

    private CompletableFuture<Void> showPlayerForShutdown() {
        Player player = getPlayer();
        if (player == null) return CompletableFuture.completedFuture(null);
        List<CompletableFuture<Void>> cleanup = new ArrayList<>();
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            cleanup.add(HMCCScheduler.requireEntityCleanup(viewer,
                () -> viewer.showPlayer(HMCCosmeticsPlugin.getInstance(), player)));
            cleanup.add(HMCCScheduler.requireEntityCleanup(player,
                () -> player.showPlayer(HMCCosmeticsPlugin.getInstance(), viewer)));
        }
        return CompletableFuture.allOf(cleanup.toArray(CompletableFuture[]::new));
    }

    public void hideCosmetics(@NotNull HiddenReason reason) {
        if (hiddenReason.contains(reason)) return;

        PlayerCosmeticHideEvent event = new PlayerCosmeticHideEvent(this, reason);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return;
        }
        hiddenReason.add(reason);
        if (hasCosmeticInSlot(CosmeticSlot.BALLOON)) {
            despawnBalloon();
            //getBalloonManager().removePlayerFromModel(getPlayer());
            //getBalloonManager().sendRemoveLeashPacket();
        }
        if (hasCosmeticInSlot(CosmeticSlot.BACKPACK)) {
            despawnBackpack();
        }
        updateCosmetic();
        MessagesUtil.sendDebugMessages("HideCosmetics");
    }

    /**
     * This is used to silently add a hidden flag to the user. This will not trigger any events or checks, nor do anything else
     * @param reason
     */
    public void silentlyAddHideFlag(@NotNull HiddenReason reason) {
        if (!hiddenReason.contains(reason)) hiddenReason.add(reason);
    }

    public void showCosmetics(@NotNull HiddenReason reason) {
        if (hiddenReason.isEmpty()) return;
        if (!hiddenReason.contains(reason)) return;

        PlayerCosmeticShowEvent event = new PlayerCosmeticShowEvent(this, reason);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return;
        }

        hiddenReason.remove(reason);
        if (isHidden()) return;
        if (hasCosmeticInSlot(CosmeticSlot.BALLOON)) {
            if (!isBalloonSpawned()) respawnBalloon();
            CosmeticBalloonType balloonType = (CosmeticBalloonType) getCosmetic(CosmeticSlot.BALLOON);
            getBalloonManager().addPlayerToModel(this, balloonType);
            List<Player> viewer = HMCCPacketManager.getViewers(getEntity().getLocation());
            HMCCPacketManager.sendLeashPacket(getBalloonManager().getPufferfishBalloonId(), getPlayer().getEntityId(), viewer);
        }
        if (hasCosmeticInSlot(CosmeticSlot.BACKPACK)) {
            if (!isBackpackSpawned()) respawnBackpack();
            if (userBackpackManager != null) {
                CosmeticBackpackType cosmeticBackpackType = (CosmeticBackpackType) getCosmetic(CosmeticSlot.BACKPACK);
                ItemStack item = getUserCosmeticItem(cosmeticBackpackType);
                userBackpackManager.setItem(item);
            }
        }
        updateCosmetic();
        MessagesUtil.sendDebugMessages("ShowCosmetics");
    }

    public boolean isHidden() {
        return !hiddenReason.isEmpty();
    }

    public boolean isHidden(HiddenReason reason) {
        return hiddenReason.contains(reason);
    }

    public @NotNull List<HiddenReason> getHiddenReasons() {
        return hiddenReason;
    }

    private boolean reconcileEnvironment(Player player, BooleanSupplier current, boolean add) {
        boolean mode = Settings.isDisabledGamemodesEnabled()
                && Settings.getDisabledGamemodes().contains(player.getGameMode().toString());
        boolean world = Settings.getDisabledWorlds().contains(player.getWorld().getName());
        if (add) {
            if (mode && !isHidden(HiddenReason.GAMEMODE)) hideCosmetics(HiddenReason.GAMEMODE);
            if (!current.getAsBoolean() || destroyed) return false;
            if (world && !isHidden(HiddenReason.WORLD)) hideCosmetics(HiddenReason.WORLD);
            return current.getAsBoolean() && !destroyed;
        }
        if (!mode && isHidden(HiddenReason.GAMEMODE)) showCosmetics(HiddenReason.GAMEMODE);
        if (!current.getAsBoolean() || destroyed) return false;
        if (!world && isHidden(HiddenReason.WORLD)) showCosmetics(HiddenReason.WORLD);
        return current.getAsBoolean() && !destroyed;
    }

    /** Reconcile command resets on the owner thread. External restrictions belong to their providers. */
    @ApiStatus.Internal
    public void clearInactiveHiddenReasons() {
        Player player = getPlayer();
        if (player == null) return;
        BooleanSupplier activeSession = () -> getPlayer() == player && CosmeticUsers.getUser(uniqueId) == this;
        if (!reconcileEnvironment(player, activeSession, true)
                || !reconcileEnvironment(player, activeSession, false)) return;
        for (HiddenReason reason : List.copyOf(hiddenReason)) {
            boolean active = switch (reason) {
                case COMMAND, ACTION, NONE -> false;
                case DISABLED -> Settings.isAllPlayersHidden();
                case GAMEMODE, WORLD -> true;
                case POTION -> player.hasPotionEffect(PotionEffectType.INVISIBILITY);
                case VANISH -> Hooks.isInvisible(uniqueId);
                case WORLDGUARD, EMOTE, PLUGIN -> true;
            };
            if (!active) showCosmetics(reason);
        }
    }

    public void clearHiddenReasons() {
        hiddenReason.clear();
    }

    public enum HiddenReason {
        NONE,
        WORLDGUARD,
        PLUGIN,
        VANISH,
        POTION,
        ACTION,
        COMMAND,
        EMOTE,
        GAMEMODE,
        WORLD,
        DISABLED
    }
}
