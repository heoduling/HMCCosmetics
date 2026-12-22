package com.hibiscusmc.hmccosmetics.util;

import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import me.lojosho.hibiscuscommons.nms.NMSHandlers;
import org.bukkit.*;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;

public class HMCCServerUtils {

    private static String COLOR_CHAR = "&";

    /**
     * Converts a bukkit gamemode into an integer for use in packets
     * @param gamemode Bukkit gamemode to convert.
     * @return int of the gamemode
     */
    public static int convertGamemode(final GameMode gamemode) {
        return switch (gamemode) {
            case SURVIVAL -> 0;
            case CREATIVE -> 1;
            case ADVENTURE -> 2;
            case SPECTATOR -> 3;
        };
    }

    public static org.bukkit.entity.Entity getEntity(int entityId, World world) {
        return NMSHandlers.getHandler().getUtilHandler().getEntity(entityId, world);
    }

    // The dye menu has a white fallback. Commands must distinguish invalid input from white.
    public static Color hex2Rgb(String colorStr) {
        Color color = parseColor(colorStr);
        return color == null ? Color.WHITE : color;
    }

    public static @Nullable Color parseColor(String text) {
        if (text.startsWith("#") || text.startsWith("0x") || text.startsWith("0X")) {
            String hex = text.substring(text.startsWith("#") ? 1 : 2);
            if (!hex.matches("[0-9a-fA-F]{6}")) return null;
            return Color.fromRGB(Integer.parseInt(hex, 16));
        }
        String[] parts = text.split(",", -1);
        if (parts.length != 3) return null;
        int rgb = 0;
        for (String part : parts) {
            String value = part.trim();
            if (!value.matches("[0-9]{1,3}")) return null;
            int channel = Integer.parseInt(value);
            if (channel > 255) return null;
            rgb = (rgb << 8) | channel;
        }
        return Color.fromRGB(rgb);
    }

    /**
     * This takes in a string like 55,49,181 to convert it into a Bukkit Color
     * @param colorStr
     * @return
     */
    public static Color rgbToRgb(String colorStr) {
        if (colorStr.contains(",")) {
            String[] colors = colorStr.split(",", 3);
            if (colors.length == 3) {
                return Color.fromRGB(Integer.parseInt(colors[0]), Integer.parseInt(colors[1]), Integer.parseInt(colors[2]));
            }
        }

        return Color.WHITE;
    }

    private static BigInteger getBigInteger(String string) {
        try {
            return new BigInteger(string);
        } catch (Exception e) {
            return BigInteger.valueOf(1);
        }
    }

    /**
     * Parse a color from a string.
     * Formats: #RRGGBB; R,G,B
     *
     * @param color The string
     * @return The color, if the string can't be parsed, null is returned
     */
    public static Color colorFromString(@Nullable String color) {
        if (color == null) {
            return null;
        }
        try {
            var decodedColor = java.awt.Color.decode(color.startsWith("#") ? color : "#" + color);
            return Color.fromRGB(decodedColor.getRed(), decodedColor.getGreen(), decodedColor.getBlue());
        } catch (NumberFormatException invalidHex) {
            try {
                var rgbValues = Arrays.stream(color.split(",")).map(Integer::parseInt).toArray(Integer[]::new);
                return Color.fromRGB(rgbValues[0], rgbValues[1], rgbValues[2]);
            } catch (Exception invalidRgb) {
                return null;
            }
        }
    }

    public static int getNextYaw(final int current, final int rotationSpeed) {
        int nextYaw = current + rotationSpeed;
        if (nextYaw > 179) {
            nextYaw = (current + rotationSpeed) - 358;
            return nextYaw;
        }
        return nextYaw;
    }

    public static NamespacedKey getCosmemeticMobKey() {
        return new NamespacedKey(HMCCosmeticsPlugin.getInstance(), "cosmeticmob");
    }

    public static NamespacedKey getWardrobeDummyItemKey() {
        return new NamespacedKey(HMCCosmeticsPlugin.getInstance(), "wardrobe_dummy_item");
    }
}
