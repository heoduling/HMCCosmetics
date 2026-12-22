package com.hibiscusmc.hmccosmetics.gui.action.actions;

import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import me.lojosho.hibiscuscommons.HibiscusCommonsPlugin;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.gui.action.Action;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public class ActionConsoleCommand extends Action {

    public ActionConsoleCommand() {
        super("console-command");
    }

    @Override
    public void run(Player viewer, CosmeticHolder cosmeticHolder, String raw) {
        dispatch(viewer, cosmeticHolder, raw, null);
    }

    public void dispatch(Player viewer, CosmeticHolder holder, String raw, Runnable remaining) {
        // Resolve player placeholders before leaving the player's region.
        String command = Hooks.processPlaceholders(viewer, raw);
        if (!HibiscusCommonsPlugin.isOnFolia()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            if (remaining != null) remaining.run();
            return;
        }
        CosmeticUser session = CosmeticUsers.getUser(viewer);
        HMCCScheduler.run(() -> {
            if (!viewer.isOnline() || CosmeticUsers.getUser(viewer) != session) return;
            if (holder instanceof CosmeticUser owner && CosmeticUsers.getUser(owner.getUniqueId()) != owner) return;
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            if (remaining == null) return;
            HMCCScheduler.runEntity(viewer, () -> {
                if (!viewer.isOnline() || CosmeticUsers.getUser(viewer) != session) return;
                if (holder instanceof CosmeticUser owner && CosmeticUsers.getUser(owner.getUniqueId()) != owner) return;
                remaining.run();
            });
        });
    }

    @Override
    public void run(@NotNull CosmeticUser user, String raw) {
        run(user.getPlayer(), user, raw);
    }
}
