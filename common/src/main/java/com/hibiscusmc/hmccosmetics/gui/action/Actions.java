package com.hibiscusmc.hmccosmetics.gui.action;

import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticHolder;
import com.hibiscusmc.hmccosmetics.gui.action.actions.*;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import org.apache.commons.lang3.StringUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import me.lojosho.shaded.configurate.ConfigurationNode;
import me.lojosho.shaded.configurate.serialize.SerializationException;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

@SuppressWarnings("unused")
public class Actions {

    private static final Map<String, Action> actions = new ConcurrentHashMap<>();

    // [ID]
    private static final ActionMessage ACTION_MESSAGE = new ActionMessage();
    private static final ActionMenu ACTION_MENU = new ActionMenu();
    private static final ActionPlayerCommand ACTION_PLAYER_COMMAND = new ActionPlayerCommand();
    private static final ActionConsoleCommand ACTION_CONSOLE_COMMAND = new ActionConsoleCommand();
    private static final ActionCloseMenu ACTION_EXIT_MENU = new ActionCloseMenu();
    private static final ActionSound ACTION_SOUND = new ActionSound();
    private static final ActionEquip ACTION_EQUIP = new ActionEquip();
    private static final ActionUnequip ACTION_UNEQUIP = new ActionUnequip();
    private static final ActionCosmeticShow ACTION_SHOW = new ActionCosmeticShow();
    private static final ActionCosmeticHide ACTION_HIDE = new ActionCosmeticHide();
    private static final ActionCosmeticToggle ACTION_TOGGLE = new ActionCosmeticToggle();
    private static final ActionEquipRandom ACTION_EQUIP_RANDOM = new ActionEquipRandom();

    public static Action getAction(@NotNull String id) {
        return actions.get(id.toUpperCase());
    }

    public static boolean isAction(@NotNull String id) {
        return actions.containsKey(id.toUpperCase());
    }

    public static void addAction(Action action) {
        actions.put(action.getId().toUpperCase(), action);
    }

    public static void collectClickActions(ConfigurationNode config, ClickType click, List<String> actions)
            throws SerializationException {
        append(config, "any", actions);
        if (click == null) return;
        if (click.isLeftClick()) append(config, "left-click", actions);
        if (click.isRightClick()) append(config, "right-click", actions);
        if (click == ClickType.SHIFT_LEFT) append(config, "shift-left-click", actions);
        if (click == ClickType.SHIFT_RIGHT) append(config, "shift-right-click", actions);
    }

    private static void append(ConfigurationNode config, String key, List<String> actions) throws SerializationException {
        ConfigurationNode node = config.node(key);
        if (!node.virtual()) actions.addAll(node.getList(String.class));
    }

    public static void runActions(Player viewer, CosmeticHolder cosmeticHolder, @NotNull List<String> raw) {
        for (int i = 0; i < raw.size(); i++) {
            String a = raw.get(i);
            String id = StringUtils.substringBetween(a, "[", "]");
            String message = StringUtils.substringAfter(a, "] ");
            MessagesUtil.sendDebugMessages("ID is " + id + " // Raw Data is " + message);
            if (id != null && isAction(id.toUpperCase())) {
                Action action = getAction(id);
                if (action == ACTION_CONSOLE_COMMAND) {
                    List<String> rest = List.copyOf(raw.subList(i + 1, raw.size()));
                    ACTION_CONSOLE_COMMAND.dispatch(viewer, cosmeticHolder, message,
                            rest.isEmpty() ? null : () -> runActions(viewer, cosmeticHolder, rest));
                    return;
                }
                action.run(viewer, cosmeticHolder, message);
            } else {
                MessagesUtil.sendDebugMessages("Invalid Action ID (" + id + ") used in menus (Full raw: '" + a + "'). Make sure all actions are properly typed out. Here are all possible actions: " + actions.keySet(), Level.WARNING);
            }
        }
    }

    public static void runActions(CosmeticUser user, @NotNull List<String> raw) {
        runActions(user.getPlayer(), user, raw);
    }
}
