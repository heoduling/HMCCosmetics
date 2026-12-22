package com.hibiscusmc.hmccosmetics.database.types;

import com.hibiscusmc.hmccosmetics.config.Settings;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetics;
import com.hibiscusmc.hmccosmetics.database.UserData;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import org.apache.commons.lang3.EnumUtils;
import org.bukkit.Color;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public abstract class Data {

    public abstract void setup();

    public abstract void save(CosmeticUser user);

    @Nullable
    public abstract CompletableFuture<UserData> get(UUID uniqueId);

    public abstract void clear(UUID uniqueId);

    /**
     * Releases the connection when the plugin is disabled, so a PlugManX reload doesn't leave it open.
     */
    public void close() {
        // Override
    }

    // BACKPACK=colorfulbackpack&RRGGBB,HELMET=niftyhat,BALLOON=colorfulballoon,CHESTPLATE=niftychestplate
    @NotNull
    public final String serializeData(@NotNull CosmeticUser user) {
        StringBuilder data = new StringBuilder();
        if (user.isHidden()) {
            for (CosmeticUser.HiddenReason reason :  user.getHiddenReasons()) {
                if (!shouldHiddenSave(reason)) continue;
                if (!data.isEmpty()) data.append(",");
                data.append("HIDDEN=").append(reason);
            }
        }
        for (Cosmetic cosmetic : user.getCosmetics()) {
            Color color = user.getCosmeticColor(cosmetic.getSlot());
            String input = cosmetic.getSlot() + "=" + cosmetic.getId();
            if (color != null) input = input + "&" + color.asRGB();
            if (data.isEmpty()) {
                data.append(input);
                continue;
            }
            data.append(",").append(input);
        }
        user.getPendingCosmetics().forEach((slot, pending) -> {
            if (user.getCosmetic(slot) != null) return;
            if (!data.isEmpty()) data.append(",");
            data.append(slot).append("=").append(pending.id());
            if (pending.color() != -1) data.append("&").append(pending.color());
        });
        return data.toString();
    }

    @NotNull
    public final Map<CosmeticSlot, Map.Entry<Cosmetic, Integer>> deserializeData(@NotNull String raw) {
        return deserializeData(raw, null);
    }

    final Map<CosmeticSlot, Map.Entry<Cosmetic, Integer>> deserializeData(String raw, @Nullable UserData userData) {
        Map<CosmeticSlot, Map.Entry<Cosmetic, Integer>> cosmetics = new ConcurrentHashMap<>();

        String[] rawData = raw.split(",");
        for (String a : rawData) {
            if (a == null || a.isEmpty()) continue;
            String[] splitData = a.split("=", 2);
            CosmeticSlot slot = null;

            MessagesUtil.sendDebugMessages("First split (suppose slot) " + splitData[0]);
            if (splitData[0].equalsIgnoreCase("HIDDEN")) {
                if (userData == null || Settings.isForceShowOnJoin() || splitData.length < 2) continue;
                // Older rows could concatenate several HIDDEN= fields without commas.
                for (String value : splitData[1].split("HIDDEN=")) {
                    var reason = EnumUtils.getEnum(CosmeticUser.HiddenReason.class, value);
                    if (reason != null && shouldHiddenSave(reason)) userData.addHiddenReason(reason);
                }
                continue;
            }
            if (CosmeticSlot.valueOf(splitData[0]) != null) slot = CosmeticSlot.valueOf(splitData[0]);
            if (slot == null || splitData.length < 2) continue;
            String[] parts = splitData[1].split("&", 2);
            Cosmetic cosmetic = Cosmetics.getCosmetic(parts[0]);
            // Resolve missing IDs on the player thread. The registry may change during the SQL read.
            if (cosmetic == null && (userData == null || Cosmetics.isDefinitionRemoved(parts[0]))) continue;
            int color = parts.length == 2 ? Integer.parseInt(parts[1]) : -1;
            if (cosmetic == null) {
                userData.getPending().put(slot, new UserData.PendingCosmetic(parts[0], color));
            } else {
                cosmetics.put(slot, Map.entry(cosmetic, color));
            }
        }

        return cosmetics;
    }

    private boolean shouldHiddenSave(CosmeticUser.HiddenReason reason) {
        // Vanish, region and other temporary restrictions are determined by the current session.
        return reason == CosmeticUser.HiddenReason.COMMAND || reason == CosmeticUser.HiddenReason.ACTION;
    }
}
