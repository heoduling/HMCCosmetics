package com.hibiscusmc.hmccosmetics.user;

import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Objects;

/** Compare Adventure-backed packet lines without forcing both sides through deepConverted(). */
public final class PacketLoreComparison {
    private static volatile Access access;

    private PacketLoreComparison() {}

    public static void initialize() {
        try {
            Class<?> paper = Class.forName("io.papermc.paper.datacomponent.item.PaperItemLore");
            Class<?> lore = Class.forName("net.minecraft.world.item.component.ItemLore");
            Class<?> wrapper = Class.forName("io.papermc.paper.adventure.AdventureComponent");
            var lookup = MethodHandles.publicLookup();
            Access candidate = new Access(paper, wrapper,
                    lookup.findVirtual(paper, "getHandle", MethodType.methodType(lore))
                            .asType(MethodType.methodType(Object.class, Object.class)),
                    lookup.findVirtual(lore, "lines", MethodType.methodType(List.class))
                            .asType(MethodType.methodType(List.class, Object.class)),
                    lookup.findVirtual(wrapper, "adventure$component", MethodType.methodType(Component.class))
                            .asType(MethodType.methodType(Component.class, Object.class)));
            candidate.verify();
            access = candidate;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable unavailable) {
            access = null;
            HMCCosmeticsPlugin.getInstance().getLogger().info("Packet lore comparison: fallback (" + unavailable + ")");
            return;
        }
        HMCCosmeticsPlugin.getInstance().getLogger().info("Packet lore comparison: enabled");
    }

    static boolean same(ItemLore left, ItemLore right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        Access current = access;
        if (current != null && current.paper.isInstance(left) && current.paper.isInstance(right)) {
            try {
                return current.matches(left, right);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                // A changed server implementation must not break equipment packets.
                access = null;
            }
        }
        return Objects.equals(left, right);
    }

    private record Access(Class<?> paper, Class<?> wrapper, MethodHandle handle,
                          MethodHandle lines, MethodHandle component) {
        void verify() throws Throwable {
            Component sample = Component.text("sample", NamedTextColor.BLUE);
            ItemLore first = ItemLore.lore(List.of(sample));
            ItemLore equal = ItemLore.lore(List.of(Component.text("sample", NamedTextColor.BLUE)));
            ItemLore changed = ItemLore.lore(List.of(Component.text("sample", NamedTextColor.RED)));
            Object nativeLore = handle.invokeExact((Object) first);
            List<?> raw = (List<?>) lines.invokeExact(nativeLore);
            if (raw.size() != 1 || !wrapper.isInstance(raw.get(0))
                    || !sample.equals((Component) component.invokeExact(raw.get(0)))
                    || !matches(first, equal) || matches(first, changed)) {
                throw new IllegalStateException("Lore round trip failed");
            }
        }

        boolean matches(ItemLore left, ItemLore right) throws Throwable {
            Object a = handle.invokeExact((Object) left);
            Object b = handle.invokeExact((Object) right);
            if (a == b) return true;
            List<?> first = (List<?>) lines.invokeExact(a);
            List<?> second = (List<?>) lines.invokeExact(b);
            if (first.size() != second.size()) return false;
            for (int i = 0; i < first.size(); i++) {
                Object x = first.get(i);
                Object y = second.get(i);
                if (x == y) continue;
                if (!wrapper.isInstance(x) || !wrapper.isInstance(y)) return Objects.equals(left, right);
                Component original = (Component) component.invokeExact(x);
                Component incoming = (Component) component.invokeExact(y);
                if (!original.equals(incoming)) return false;
            }
            return true;
        }
    }
}
