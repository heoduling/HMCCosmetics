package com.hibiscusmc.hmccosmetics.gui.special;

import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import org.bukkit.Color;
import org.bukkit.entity.Player;

import org.jetbrains.annotations.NotNull;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class DyeMenuProvider {

    private static DyeMenu instance = null;

    /**
     * Sets the provider of the DyeMenu. Check {@link DyeMenuProvider#hasMenuProvider()} before attempting to set this,
     * it is locked once a dye menu has been set!
     * @param dyeMenu The dye menu implementation that wishes to be the provider.
     * @throws IllegalStateException IllegalStateException will be thrown if a dye menu provider already is set by another plugin.
     */
    public static void setDyeMenuProvider(@NotNull DyeMenu dyeMenu) throws IllegalStateException {
        if (instance != null) {
            throw new IllegalStateException("DyeMenu Implementation has already been set by another plugin.");
        }
        instance = dyeMenu;
    }

    /**
     * Called when wishing to dye a cosmetic to hand it off to the dye menu implementation
     * @param viewer The viewer of the menu
     * @param cosmeticHolder The cosmetic holder that the player viewer wishing to modify (could be themselves or another CosmeticHolder)
     * @param cosmetic The cosmetic the user wishes to dye
     * @throws IllegalStateException IllegalStateException will be thrown if the dye menu instance is null (Check {@link DyeMenuProvider#hasMenuProvider()} before calling)
     */
    public static void openMenu(@NotNull Player viewer, @NotNull CosmeticHolder cosmeticHolder, @NotNull Cosmetic cosmetic) throws IllegalStateException {
        if (instance == null) {
            throw new IllegalStateException("Unable to open a dye menu without instance of it.");
        }
        instance.openMenu(viewer, cosmeticHolder, cosmetic);
    }

    public static void openMenu(Player viewer, CosmeticHolder holder, Cosmetic cosmetic, Runnable onEquip) {
        if (instance == null) throw new IllegalStateException("No dye menu provider registered.");
        instance.openMenu(viewer, holder, cosmetic, onEquip);
    }

    private record MenuConfirmation(BooleanSupplier allowed, Runnable action) implements Runnable {
        @Override public void run() { action.run(); }
    }

    public static void openMenu(Player viewer, CosmeticHolder holder, Cosmetic cosmetic,
                                BooleanSupplier allowed, Runnable onEquip) {
        openMenu(viewer, holder, cosmetic, new MenuConfirmation(allowed, onEquip));
    }

    /** Each window owns one confirmation. Re-resolve permissions and the definition after a reload. */
    public static Consumer<Color> confirmation(Player viewer, CosmeticHolder holder, Cosmetic original, Runnable onEquip) {
        BooleanSupplier unchanged = holder instanceof CosmeticUser user
                ? user.unchangedDyeSlot(original.getSlot()) : () -> true;
        return new Consumer<>() {
            private boolean submitted;

            @Override
            public void accept(Color color) {
                if (submitted) return;
                submitted = true;
                if (!viewer.isOnline() || !canOpenDyeMenu()) return;
                Cosmetic current = original.currentDyeDefinition();
                if (current == null || !current.isDyeable()) return;
                if (holder instanceof CosmeticUser user) {
                    Player owner = user.getPlayer();
                    if (owner == null || CosmeticUsers.getUser(owner) != user || !HMCCScheduler.ownsEntity(owner)) return;
                }
                if (onEquip instanceof MenuConfirmation menu && !menu.allowed().getAsBoolean()) return;
                if (!unchanged.getAsBoolean() || !holder.canEquipCosmetic(current)) return;
                Runnable equip = () -> holder.addCosmetic(current, color);
                if (holder instanceof CosmeticUser user) {
                    if (!user.applyFromMenu(current, equip).applied()) return;
                } else {
                    equip.run();
                    if (holder.getCosmetic(current.getSlot()) != current) return;
                }
                onEquip.run();
            }
        };
    }

    /**
     * Does HMCC have a dye menu provider already set?
     * @return True if it is already set and locked; false if none have been set.
     */
    public static boolean hasMenuProvider() {
        return instance != null;
    }

    public static boolean canOpenDyeMenu() {
        return hasMenuProvider() && Settings.isDyeMenuEnabled();
    }

    /**
     * Runs the reload logic for the dye menu implementations.
     */
    public static void reload() {
        if (instance != null) instance.reload();
    }
}
