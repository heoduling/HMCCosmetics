package com.hibiscusmc.hmccosmetics.command;

import com.hibiscusmc.hmccolor.HMCColorConfig;
import com.hibiscusmc.hmccolor.HMCColorContextKt;
import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.config.section.Wardrobe;
import com.hibiscusmc.hmccosmetics.config.section.WardrobeLocation;
import com.hibiscusmc.hmccosmetics.config.WardrobeSettings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetics;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticArmorType;
import com.hibiscusmc.hmccosmetics.database.Database;
import com.hibiscusmc.hmccosmetics.gui.Menu;
import com.hibiscusmc.hmccosmetics.gui.Menus;
import com.hibiscusmc.hmccosmetics.gui.special.DyeMenuProvider;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import com.hibiscusmc.hmccosmetics.util.HMCCScheduler;
import com.hibiscusmc.hmccosmetics.util.HMCCServerUtils;
import me.lojosho.hibiscuscommons.HibiscusCommonsPlugin;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;

public class CosmeticCommand implements CommandExecutor {

    private static void replyLater(CommandSender sender, Runnable reply) {
        if (sender instanceof Player player) {
            HMCCScheduler.runEntity(player, () -> {
                if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player) reply.run();
            });
        } else {
            HMCCScheduler.run(reply);
        }
    }

    private static boolean current(Player player, CosmeticUser session) {
        return player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player
                && CosmeticUsers.getUser(player) == session;
    }

    private static void onTarget(CommandSender sender, Player target, boolean silent, Consumer<CosmeticUser> action) {
        CosmeticUser session = target == null ? null : CosmeticUsers.getUser(target);
        if (session == null) {
            if (!silent) MessagesUtil.sendMessage(sender, target == null ? "invalid-player" : "cosmetic-data-unavailable");
            return;
        }
        Runnable unavailable = () -> {
            if (!silent) replyLater(sender, () -> MessagesUtil.sendMessage(sender, "invalid-player"));
        };
        Runnable task = () -> {
            if (current(target, session)) action.accept(session);
            else unavailable.run();
        };
        if (HMCCScheduler.ownsEntity(target)) task.run();
        else scheduleTarget(target, task, unavailable);
    }

    // Retiring before execution and refusing a task at submission are distinct scheduler outcomes.
    private static void scheduleTarget(Player player, Runnable task, Runnable retired) {
        HMCCosmeticsPlugin plugin = HMCCosmeticsPlugin.getInstance();
        if (!plugin.isAcceptingWork()) return;
        if (!HibiscusCommonsPlugin.isOnFolia()) {
            HMCCScheduler.runEntity(player, task);
        } else if (player.getScheduler().run(plugin, ignored -> {
            if (plugin.isAcceptingWork()) task.run();
        }, retired) == null) {
            retired.run();
        }
    }

    private static void targetedCommand(CommandSender sender, String action, String[] args, boolean silent) {
        String permission = "hmccosmetics.cmd." + action;
        if (!sender.hasPermission(permission)) {
            if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
            return;
        }

        // Consume the flag before resolving the player. A failed explicit selection must never become self.
        boolean visibility = action.equals("hide") || action.equals("show") || action.equals("toggle");
        int max = visibility || action.equals("disableall") ? 1 : action.equals("apply") ? 3 : 2;
        String[] positional = parseArguments(sender, args, silent, max);
        if (positional == null) return;
        int count = positional.length;
        if (action.equals("disableall")) {
            if (count != 1 || (!positional[0].equalsIgnoreCase("true") && !positional[0].equalsIgnoreCase("false"))) {
                if (!silent) MessagesUtil.sendMessage(sender, "not-enough-args");
                return;
            }
            disableAll(sender, Boolean.parseBoolean(positional[0]), silent);
            return;
        }
        if (count == 0 && !visibility && !action.equals("menu")) {
            if (!silent) MessagesUtil.sendMessage(sender, "not-enough-args");
            return;
        }
        int targetIndex = visibility ? 0 : 1;
        if ((count > targetIndex && !sender.hasPermission(permission + ".other"))
                || (count == 3 && !sender.hasPermission(permission + ".color"))) {
            if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
            return;
        }
        Player target = count > targetIndex ? Bukkit.getPlayerExact(positional[targetIndex])
                : sender instanceof Player self ? self : null;
        if (target == null) {
            if (!silent) MessagesUtil.sendMessage(sender, "invalid-player");
            return;
        }

        String id = count == 0 ? null : positional[0];
        switch (action) {
            case "hide", "show", "toggle" -> onTarget(sender, target, silent, user -> {
                boolean hide = action.equals("hide") || (action.equals("toggle")
                        && !user.isHidden(CosmeticUser.HiddenReason.COMMAND));
                setCommandHidden(sender, user, hide, silent);
            });
            case "apply" -> {
                Color color = count == 3 ? commandColor(positional[2]) : null;
                if (count == 3 && color == null) {
                    if (!silent) MessagesUtil.sendMessage(sender, "invalid-color");
                    return;
                }
                onTarget(sender, target, silent, user -> apply(sender, target, user, id, color, silent));
            }
            case "unapply" -> onTarget(sender, target, silent, user -> unapply(sender, target, user, id, silent));
            case "menu" -> onTarget(sender, target, silent, user -> {
                Menu menu = id == null ? Menus.getDefaultMenu() : Menus.getMenu(id);
                if (menu != null) menu.openMenu(user);
                else if (!silent) replyLater(sender, () -> MessagesUtil.sendMessage(sender, "invalid-menu"));
            });
        }
    }

    private static String[] parseArguments(CommandSender sender, String[] args, boolean silent, int max) {
        String[] positional = new String[max];
        int count = 0;
        boolean flag = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("-s")) {
                if (!silent) {
                    MessagesUtil.sendMessage(sender, "no-permission");
                    return null;
                }
                if (flag) return null;
                flag = true;
            } else if (count == max || args[i].isBlank()) {
                if (!silent) MessagesUtil.sendMessage(sender, "not-enough-args");
                return null;
            } else {
                positional[count++] = args[i];
            }
        }
        return count == max ? positional : java.util.Arrays.copyOf(positional, count);
    }

    private static Color commandColor(String text) {
        Color color = HMCCServerUtils.parseColor(text);
        if (color != null || text.startsWith("#") || text.startsWith("0x") || text.contains(",")) return color;
        if (!Hooks.isActiveHook("HMCColor")) return null;
        HMCColorConfig.Colors named = HMCColorContextKt.getHmcColor().getConfig().getColors().get(text);
        return named == null ? null : named.getBaseColor().getColor();
    }

    private static void apply(CommandSender sender, Player player, CosmeticUser user, String id, Color color, boolean silent) {
        Cosmetic cosmetic = Cosmetics.getCosmetic(id);
        if (cosmetic == null) {
            if (!silent) replyLater(sender, () -> MessagesUtil.sendMessage(sender, "invalid-cosmetic"));
            return;
        }
        if (sender instanceof Player && !user.canEquipCosmetic(cosmetic)) {
            if (!silent) MessagesUtil.sendMessage(player, "no-cosmetic-permission");
            return;
        }
        Cosmetic equipped = user.tryEquipCosmetic(cosmetic, color);
        if (equipped == null) return;
        if (!(equipped instanceof CosmeticArmorType)) user.updateCosmetic(equipped.getSlot());
        if (!silent) notifyEquipment(player, equipped, "equip-cosmetic");
    }

    private static void unapply(CommandSender sender, Player player, CosmeticUser user, String slot, boolean silent) {
        Set<CosmeticSlot> slots;
        if (slot.equalsIgnoreCase("all")) {
            slots = new java.util.HashSet<>(user.getSlotsWithCosmetics());
            slots.addAll(user.getPendingCosmetics().keySet());
        } else {
            String rawSlot = slot.toUpperCase(java.util.Locale.ROOT);
            if (!CosmeticSlot.contains(rawSlot)) {
                if (!silent) replyLater(sender, () -> MessagesUtil.sendMessage(sender, "invalid-slot"));
                return;
            }
            slots = Set.of(CosmeticSlot.valueOf(rawSlot));
        }
        for (CosmeticSlot key : slots) {
            Cosmetic cosmetic = user.getCosmetic(key);
            if (cosmetic == null) {
                if (user.getPendingCosmetics().containsKey(key)) user.removeCosmeticSlot(key);
                else if (!silent) replyLater(sender, () -> MessagesUtil.sendMessage(sender, "no-cosmetic-slot"));
                continue;
            }
            user.removeCosmeticSlot(key);
            if (user.hasCosmeticInSlot(key)) continue;
            user.updateCosmetic(key);
            if (!silent) notifyEquipment(player, cosmetic, "unequip-cosmetic");
        }
    }

    private static void notifyEquipment(Player player, Cosmetic cosmetic, String key) {
        ItemStack item = cosmetic.getItem();
        Component name = HibiscusCommonsPlugin.isOnPaper() && item != null
                ? item.effectiveName() : Component.text(cosmetic.getId());
        MessagesUtil.sendMessage(player, key, TagResolver.resolver(
                Placeholder.parsed("cosmetic", cosmetic.getId()),
                Placeholder.parsed("player", player.getName()),
                Placeholder.parsed("cosmeticslot", cosmetic.getSlot().toString()),
                Placeholder.component("cosmetic_item_name", name)));
    }

    private static void disableAll(CommandSender sender, boolean disabled, boolean silent) {
        HMCCosmeticsPlugin plugin = HMCCosmeticsPlugin.getInstance();
        Set<CosmeticUser> users;
        // Join initialization checks the flag and publishes the session under the same monitor.
        synchronized (plugin) {
            Settings.setAllPlayersHidden(disabled);
            users = CosmeticUsers.values();
        }
        int total = users.size();
        AtomicInteger remaining = new AtomicInteger(total);
        AtomicInteger skipped = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        Runnable report = () -> {
            if (silent || !plugin.isAcceptingWork()) return;
            replyLater(sender, () -> {
                if (skipped.get() == 0 && failed.get() == 0 && Settings.isAllPlayersHidden() == disabled)
                    MessagesUtil.sendMessage(sender, disabled ? "disabled-all" : "enabled-all");
                Component message = MessagesUtil.processString(null, "disableall-summary", TagResolver.resolver(
                        Placeholder.unparsed("mode", Boolean.toString(disabled)),
                        Placeholder.unparsed("done", Integer.toString(total - skipped.get() - failed.get())),
                        Placeholder.unparsed("skipped", skipped.toString()),
                        Placeholder.unparsed("failed", failed.toString())));
                if (message != null) sender.sendMessage(message);
            });
        };
        if (total == 0) report.run();
        Runnable finish = () -> {
            if (remaining.decrementAndGet() == 0) report.run();
        };
        Runnable skip = () -> {
            skipped.incrementAndGet();
            finish.run();
        };
        for (CosmeticUser user : users) {
            Player target = Bukkit.getPlayer(user.getUniqueId());
            if (target == null) {
                skip.run();
                continue;
            }
            Consumer<RuntimeException> failure = error -> {
                failed.incrementAndGet();
                plugin.getLogger().log(Level.WARNING, "disableall failed for " + user.getUniqueId(), error);
            };
            try {
                scheduleTarget(target, () -> {
                    try {
                        if (!current(target, user) || Settings.isAllPlayersHidden() != disabled) {
                            skipped.incrementAndGet();
                            return;
                        }
                        CosmeticUser.HiddenReason reason = CosmeticUser.HiddenReason.DISABLED;
                        if (disabled) user.hideCosmetics(reason);
                        else user.showCosmetics(reason);
                        if (user.isHidden(reason) != disabled) skipped.incrementAndGet();
                    } catch (RuntimeException ex) {
                        failure.accept(ex);
                    } finally {
                        finish.run();
                    }
                }, skip);
            } catch (RuntimeException ex) {
                failure.accept(ex);
                finish.run();
            }
        }
    }

    private static void setCommandHidden(CommandSender sender, CosmeticUser user, boolean hide, boolean silent) {
        if (hide) user.hideCosmetics(CosmeticUser.HiddenReason.COMMAND);
        else user.showCosmetics(CosmeticUser.HiddenReason.COMMAND);
        if (silent) return;

        // Events can veto a change, and menu or server restrictions can still hide cosmetics.
        String key;
        if (hide && user.isHidden(CosmeticUser.HiddenReason.COMMAND)) key = "hide-cosmetic";
        else if (hide) key = user.isHidden() ? "hide-cosmetic-still-hidden" : "hide-cosmetic-failed";
        else if (!user.isHidden()) key = "show-cosmetic";
        else if (user.getHiddenReasons().size() == 1 && user.isHidden(CosmeticUser.HiddenReason.ACTION)) key = "show-cosmetic-menu-hidden";
        else key = "show-cosmetic-still-hidden";
        if (sender instanceof Player player && HMCCScheduler.ownsEntity(player)) MessagesUtil.sendMessage(sender, key);
        else replyLater(sender, () -> MessagesUtil.sendMessage(sender, key));
    }

    // cosmetics apply cosmetics playerName
    //             0      1        2

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String @NotNull [] args) {
        boolean silent = false;
        boolean console = false;

        if (!(sender instanceof Player)) {
            console = true;
        }

        if (args.length == 0) {
            if (console) {
                return true;
            }
            if (!sender.hasPermission("hmccosmetics.cmd.default")) {
                MessagesUtil.sendMessage(sender, "no-permission");
                return true;
            }

            CosmeticUser user = CosmeticUsers.getUser(((Player) sender).getUniqueId());
            Menu menu = Menus.getDefaultMenu();

            if (user == null) {
                MessagesUtil.sendMessage(sender, "invalid-player");
                return true;
            }

            if (menu == null) {
                MessagesUtil.sendMessage(sender, "invalid-menu");
                return true;
            }

            menu.openMenu(user);
            return true;
        }
        Player player = sender instanceof Player ? (Player) sender : null;

        String firstArgs = args[0].toLowerCase();

        if (sender.hasPermission("HMCCosmetics.cmd.silent") || sender.isOp()) {
            for (String singleArg : args) {
                if (singleArg.equalsIgnoreCase("-s")) {
                    silent = true;
                    break;
                }
            }
        }

        switch (firstArgs) {
            case ("reload") -> {
                if (!sender.hasPermission("HMCCosmetics.cmd.reload") && !sender.isOp()) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }
                HMCCosmeticsPlugin.setup();
                if (!silent) MessagesUtil.sendMessage(sender, "reloaded");
                return true;
            }
            case "apply", "unapply", "menu", "hide", "show", "toggle", "disableall" -> {
                targetedCommand(sender, firstArgs, args, silent);
                return true;
            }
            case ("wardrobes") -> {
                if (sender instanceof Player) player = ((Player) sender).getPlayer();

                if (args.length == 1) {
                    if (!silent) MessagesUtil.sendMessage(sender, "not-enough-args");
                    return true;
                }

                if (sender.hasPermission("hmccosmetics.cmd.wardrobe.other")) {
                    if (args.length >= 3) player = Bukkit.getPlayer(args[2]);
                }

                if (!sender.hasPermission("hmccosmetics.cmd.wardrobe")) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }

                if (player == null) {
                    if (!silent) MessagesUtil.sendMessage(sender, "invalid-player");
                    return true;
                }

                if (!WardrobeSettings.getWardrobeNames().contains(args[1])) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-wardrobes");
                    return true;
                }
                Wardrobe wardrobe = WardrobeSettings.getWardrobe(args[1]);

                CosmeticUser user = CosmeticUsers.getUser(player);
                if (user == null) {
                    if (!silent) MessagesUtil.sendMessage(sender, "cosmetic-data-unavailable");
                    return true;
                }

                if (user.isInWardrobe()) {
                    user.leaveWardrobe(false);
                } else {
                    user.enterWardrobe(wardrobe, false);
                }
                return true;
            }
            case ("dataclear") -> {
                if (args.length == 1) return true;
                if (!sender.hasPermission("hmccosmetics.cmd.dataclear") && !sender.isOp()) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }
                OfflinePlayer selectedPlayer = Bukkit.getOfflinePlayer(args[1]);
                String name = selectedPlayer.getName();
                Database.clearOffline(selectedPlayer.getUniqueId()).whenComplete((cleared, error) ->
                    replyLater(sender, () -> {
                        if (error != null) MessagesUtil.sendMessage(sender, "dataclear-failed");
                        else if (!cleared) MessagesUtil.sendMessage(sender, "dataclear-online");
                        else sender.sendMessage("Cleared data for " + name);
                    }));
                return true;
            }
            case ("dye") -> {
                if (player == null) return true;
                CosmeticUser user = CosmeticUsers.getUser(player);
                if (user == null) return true;
                if (!sender.hasPermission("hmccosmetics.cmd.dye") && !sender.isOp()) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }

                String[] dye = parseArguments(sender, args, silent, 2);
                if (dye == null) return true;
                if (dye.length == 0) {
                    if (!silent) MessagesUtil.sendMessage(player, "not-enough-args");
                    return true;
                }

                final String rawSlot = dye[0];
                if (!CosmeticSlot.contains(rawSlot)) {
                    if (!silent) MessagesUtil.sendMessage(player, "invalid-slot");
                    return true;
                }
                final CosmeticSlot slot = CosmeticSlot.valueOf(rawSlot); // This is checked above. While IDEs may say the slot might be null, it will not be.
                Cosmetic worn = user.getCosmetic(slot);
                final Cosmetic cosmetic = worn == null ? null : worn.currentDyeDefinition();
                if (cosmetic == null) {
                    if (!silent) MessagesUtil.sendMessage(player, "invalid-slot");
                    return true;
                }

                if (!cosmetic.isDyeable()) {
                    if (!silent) MessagesUtil.sendMessage(player, "cosmetic-not-dyeable");
                    return true;
                }
                if (dye.length == 2) {
                    if (dye[1].isEmpty()) {
                        if (!silent) MessagesUtil.sendMessage(player, "invalid-color");
                        return true;
                    }
                    Color color = HMCCServerUtils.parseColor(dye[1]);
                    if (color == null) {
                        if (!silent) MessagesUtil.sendMessage(player, "invalid-color");
                        return true;
                    }
                    user.addCosmetic(cosmetic, color); // #FFFFFF
                } else {
                    if (DyeMenuProvider.canOpenDyeMenu()) {
                        DyeMenuProvider.openMenu(player, user, cosmetic);
                    } else {
                        if (!silent) MessagesUtil.sendMessage(player, "invalid-color");
                    }
                }
            }
            case ("setwardrobesetting") -> {
                if (!sender.hasPermission("hmccosmetics.cmd.setwardrobesetting")) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }

                if (player == null) return true;

                if (args.length < 3) {
                    if (!silent) MessagesUtil.sendMessage(player, "not-enough-args");
                    return true;
                }
                String wardrobeId = args[1];
                Wardrobe wardrobe = WardrobeSettings.getWardrobe(wardrobeId);
                if (wardrobe == null) {
                    wardrobe = new Wardrobe(wardrobeId, new WardrobeLocation(null, null, null), null, -1, null, WardrobeSettings.getWardrobeDefaultFile());
                    WardrobeSettings.addWardrobe(wardrobe);
                    //MessagesUtil.sendMessage(player, "no-wardrobes");
                }

                if (args[2].equalsIgnoreCase("npclocation")) {
                    WardrobeSettings.setNPCLocation(wardrobe, player.getLocation());
                    if (!silent) MessagesUtil.sendMessage(player, "set-wardrobe-location");
                    return true;
                }

                if (args[2].equalsIgnoreCase("viewerlocation")) {
                    WardrobeSettings.setViewerLocation(wardrobe, player.getEyeLocation());
                    if (!silent) MessagesUtil.sendMessage(player, "set-wardrobe-viewing");
                    return true;
                }

                if (args[2].equalsIgnoreCase("leavelocation")) {
                    boolean automaticLeaveLocation = args.length >= 4 && args[3].equalsIgnoreCase("-none");
                    WardrobeSettings.setLeaveLocation(wardrobe, automaticLeaveLocation ? null : player.getLocation());
                    if (!silent) MessagesUtil.sendMessage(player, automaticLeaveLocation ? "set-wardrobe-leaving-auto" : "set-wardrobe-leaving");
                    return true;
                }

                if (args.length >= 4) {
                    if (args[2].equalsIgnoreCase("permission")) {
                        WardrobeSettings.setWardrobePermission(wardrobe, args[3]);
                        if (!silent) MessagesUtil.sendMessage(player, "set-wardrobe-permission");
                        return true;
                    }
                    if (args[2].equalsIgnoreCase("distance")) {
                        WardrobeSettings.setWardrobeDistance(wardrobe, Integer.parseInt(args[3]));
                        if (!silent) MessagesUtil.sendMessage(player, "set-wardrobe-distance");
                        return true;
                    }
                    if (args[2].equalsIgnoreCase("defaultmenu")) {
                        WardrobeSettings.setWardrobeDefaultMenu(wardrobe, args[3]);
                        if (!silent) MessagesUtil.sendMessage(player, "set-wardrobe-menu");
                        return true;
                    }
                }
            }
            case ("dump") -> {
                if (player == null) return true;
                CosmeticUser user = CosmeticUsers.getUser(player);
                if (user == null) return true;
                if (!sender.hasPermission("HMCCosmetic.cmd.dump") && !sender.isOp()) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }
                player.sendMessage("Passengers -> " + player.getPassengers());
                if (user.getUserBackpackManager() != null) {
                    player.sendMessage("Backpack Location -> " + user.getUserBackpackManager().getEntityManager().getLocation());
                    player.sendMessage("Cosmetic Passengers -> " + user.getUserBackpackManager().getAreaEffectEntityId());
                }

                player.sendMessage("Cosmetics -> " + user.getCosmetics());
                player.sendMessage("EntityId -> " + player.getEntityId());
                return true;
            }
            case ("debug") -> {
                if (!sender.hasPermission("hmccosmetics.cmd.debug")) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }

                if (Settings.isDebugMode()) {
                    Settings.setDebugMode(false);
                    if (!silent) MessagesUtil.sendMessage(sender, "debug-disabled");
                } else {
                    Settings.setDebugMode(true);
                    if (!silent) MessagesUtil.sendMessage(sender, "debug-enabled");
                }
            }
            case "hiddenreasons", "clearhiddenreasons" -> {
                if (!sender.hasPermission("hmccosmetics.cmd." + firstArgs)) {
                    if (!silent) MessagesUtil.sendMessage(sender, "no-permission");
                    return true;
                }
                String[] target = parseArguments(sender, args, silent, 1);
                if (target == null) return true;
                if (target.length == 1) player = Bukkit.getPlayerExact(target[0]);
                boolean clear = firstArgs.equals("clearhiddenreasons");
                boolean quiet = silent;
                onTarget(sender, player, quiet, user -> {
                    if (clear) user.clearInactiveHiddenReasons();
                    if (!quiet && (!clear || user.isHidden())) {
                        String remaining = user.getHiddenReasons().toString();
                        replyLater(sender, () -> sender.sendMessage(remaining));
                    }
                });
                return true;
            }
        }
        return true;
    }
}
