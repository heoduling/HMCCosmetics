package com.hibiscusmc.hmccosmetics.cosmetic;

import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import com.hibiscusmc.hmccosmetics.cosmetic.types.CosmeticArmorType;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import lombok.extern.slf4j.Slf4j;
import me.lojosho.hibiscuscommons.hooks.Hook;
import me.lojosho.hibiscuscommons.hooks.Hooks;
import me.lojosho.shaded.configurate.CommentedConfigurationNode;
import me.lojosho.shaded.configurate.ConfigurationNode;
import me.lojosho.shaded.configurate.yaml.YamlConfigurationLoader;
import org.bukkit.permissions.Permission;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Stream;

@Slf4j
public class Cosmetics {
    private record Registry(Map<String, Cosmetic> entries, Set<String> failed, boolean unreadable) {}
    private static volatile Registry registry = new Registry(new ConcurrentHashMap<>(), Set.of(), false);

    public static boolean isDefinitionRemoved(String id) {
        Registry snapshot = registry;
        return !snapshot.unreadable && !snapshot.failed.contains(id) && !snapshot.entries.containsKey(id);
    }

    private static CosmeticProvider PROVIDER = CosmeticProvider.Default.INSTANCE;

    public static void addCosmetic(Cosmetic cosmetic) {
        registry.entries.put(cosmetic.getId(), cosmetic);
    }

    public static void removeCosmetic(String id) {
        registry.entries.remove(id);
    }

    public static void removeCosmetic(Cosmetic cosmetic) {
        registry.entries.remove(cosmetic.getId());
    }

    @Nullable
    public static Cosmetic getCosmetic(String id) {
        return registry.entries.get(id);
    }

    @Contract(pure = true)
    @NotNull
    public static Set<Cosmetic> values() {
        return Set.copyOf(registry.entries.values());
    }

    @Contract(pure = true)
    @NotNull
    public static Set<String> keys() {
        return Set.copyOf(registry.entries.keySet());
    }

    public static boolean hasCosmetic(String id) {
        return registry.entries.containsKey(id);
    }

    public static boolean hasCosmetic(Cosmetic cosmetic) {
        return registry.entries.containsValue(cosmetic);
    }

    public static void setup() {
        setup(false);
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public static void setup(boolean startup) {
        File cosmeticFolder = new File(HMCCosmeticsPlugin.getInstance().getDataFolder() + "/cosmetics");
        if (!cosmeticFolder.exists()) {
            cosmeticFolder.mkdir();
            return;
        }

        if (!cosmeticFolder.isDirectory()) return;

        // A missing file in an incomplete load must not be interpreted as an unequip request.
        Map<String, Cosmetic> loaded = new ConcurrentHashMap<>();
        Set<String> failed = new java.util.HashSet<>();
        // Only the enable pass can defer diagnostics. Hook-ready and manual reloads always validate normally.
        Map<String, String> pending = startup ? new LinkedHashMap<>() : null;
        boolean unreadable = false;
        boolean complete = true;
        try (Stream<Path> walkStream = Files.walk(cosmeticFolder.toPath())) {
            for (Path child : walkStream.filter(Files::isRegularFile).toList()) {
                if (child.toString().contains(".yml") || child.toString().contains(".yaml")) {
                    MessagesUtil.sendDebugMessages("Scanning " + child);
                    // Loads file
                    YamlConfigurationLoader loader = YamlConfigurationLoader.builder().path(child).build();
                    CommentedConfigurationNode root;
                    try {
                        root = loader.load();
                    } catch (me.lojosho.shaded.configurate.ConfigurateException ex) {
                        complete = false;
                        unreadable = true;
                        log.error("Cannot read cosmetic file {}", child, ex);
                        continue;
                    }
                    if (!root.isMap() && (root.isList() || !root.empty())) {
                        complete = false;
                        unreadable = true;
                        log.warn("Invalid root in {}. Expected a mapping of cosmetic IDs. Keeping unresolved wear records.", child);
                        continue;
                    }
                    complete &= setupCosmetics(child, root, loaded, failed, pending);
                }
            }
        } catch (Exception e) {
            complete = false;
            unreadable = true;
            log.error("Unable to load cosmetics", e);
        }

        Map<String, Cosmetic> previous = registry.entries;
        // A valid top-level definition always wins, even when loaded from another file.
        for (String id : failed) {
            Cosmetic old = previous.get(id);
            if (old != null) loaded.putIfAbsent(id, old);
        }
        if (!complete) {
            previous.forEach(loaded::putIfAbsent);
            log.warn("Incomplete cosmetic reload. Keeping previous definitions for missing entries.");
        }
        registry = new Registry(loaded, Set.copyOf(failed), unreadable);
        for (Cosmetic old : previous.values()) {
            if (old instanceof CosmeticArmorType armor && loaded.get(old.getId()) != old) armor.clearRefreshCache();
        }
        refreshPermissions();
        if (pending != null && !pending.isEmpty()) {
            reportPending(cosmeticFolder.toPath().resolveSibling("startup-craftengine.txt"), pending, loaded.size());
        }
    }

    private static void reportPending(Path report, Map<String, String> pending, int registered) {
        try {
            // Keep one startup snapshot, including when no hook-ready event follows.
            Files.writeString(report, "Startup snapshot " + java.time.Instant.now() + " (before CraftEngine was ready)\n"
                    + "ID\tFile\tMaterial\n" + String.join("\n", pending.values()) + "\n");
            log.info("CraftEngine 物品尚未就绪，{} 项时装待复查，当前已注册 {} 项。启动明细见 {}，依赖就绪后自动复查。",
                    pending.size(), registered, report);
        } catch (java.io.IOException | SecurityException ex) {
            log.warn("Could not write {}. CraftEngine is not ready. {} pending cosmetics: {}",
                    report, pending.size(), pending.values(), ex);
        }
    }

    public static void refreshWornArmor() {
        // Each publication has its own map. Ignore work queued for an older one.
        var current = registry;
        for (var user : CosmeticUsers.values()) user.refreshArmorDefinitions(() -> current == registry);
    }

    /**
     * Register a custom {@link CosmeticProvider} to provide your own user implementation to
     * be used and queried.
     * @param provider the provider to register
     * @throws IllegalArgumentException if the provider is already registered by another plugin
     */
    public static void registerProvider(final CosmeticProvider provider) {
        if(PROVIDER != CosmeticProvider.Default.INSTANCE) {
            throw new IllegalArgumentException("CosmeticProvider already registered by %s, this conflicts with %s attempting to register their own.".formatted(
                PROVIDER.getProviderPlugin().getName(),
                provider.getProviderPlugin().getName()
            ));
        }

        PROVIDER = provider;
    }

    /**
     * Fetch the current {@link CosmeticProvider} being used.
     * @return the current {@link CosmeticProvider} being used
     */
    public static CosmeticProvider getProvider() {
        return PROVIDER;
    }

    private static final Set<String> COSMETIC_FIELDS = Set.of("slot", "item", "permission", "dyeable",
            "firstperson-item", "model", "dyeable-parts", "height", "show-lead", "balloon-offset");

    // Nested definitions indicate a misplaced ID. Never register them or descend into item data.
    private static boolean protectNested(Path file, ConfigurationNode parent, String path, Set<String> failed) {
        boolean group = parent.node("slot").virtual() && parent.node("item").virtual();
        boolean found = false;
        for (ConfigurationNode child : parent.childrenMap().values()) {
            if (!child.isMap()) continue;
            String id = child.key().toString();
            if (!group && COSMETIC_FIELDS.contains(id)) continue;
            String slot = child.node("slot").getString();
            if (slot != null && CosmeticSlot.contains(slot) && child.node("item").isMap()) {
                failed.add(id);
                found = true;
                log.warn("Misplaced cosmetic '{}' in {} at {}.{}. Move it to the top level. Keeping any previous wear record.",
                        id, file, path, id);
                protectNested(file, child, path + "." + id, failed);
            } else if (group && slot == null && child.node("item").virtual()) {
                found |= protectNested(file, child, path + "." + id, failed);
            }
        }
        return found;
    }

    private static boolean setupCosmetics(Path file, @NotNull CommentedConfigurationNode config, Map<String, Cosmetic> loaded, Set<String> failed,
                                          @Nullable Map<String, String> pending) {
        boolean complete = true;
        for (ConfigurationNode cosmeticConfig : config.childrenMap().values()) {
            String id = cosmeticConfig.key().toString();
            MessagesUtil.sendDebugMessages("Attempting to add " + id);
            boolean nested = protectNested(file, cosmeticConfig, id, failed);
            ConfigurationNode slotNode = cosmeticConfig.node("slot");
            if (slotNode.virtual()) {
                failed.add(id);
                if (!nested) complete = false;
                MessagesUtil.sendDebugMessages("Unable to create " + id + " because there is no slot defined!", Level.WARNING);
                continue;
            }
            String slot = slotNode.getString("");
            CosmeticSlot cosmeticSlot = CosmeticSlot.valueOf(slot);
            if (cosmeticSlot == null) {
                failed.add(id);
                complete = false;
                MessagesUtil.sendDebugMessages("Unable to create " + id + " because " + slotNode.getString() + " is not a valid slot!", Level.WARNING);
                continue;
            }

            try {
                Cosmetic cosmetic = PROVIDER.createCosmetic(id, cosmeticConfig, cosmeticSlot);
                if (cosmetic.getClass() == CosmeticArmorType.class) {
                    Cosmetic.ItemError error = cosmetic.configuredItemError();
                    if (error != null) {
                        failed.add(id);
                        String material = error.unresolvedMaterial();
                        if (pending != null && material != null && material.startsWith("craftengine:")) {
                            Hook hook = Hooks.getHook("craftengine");
                            if (hook != null && hook.isDetected() && !hook.isActive()) {
                                pending.put(id, id + "\t" + file + "\t" + material);
                                continue;
                            }
                        }
                        Cosmetic previous = registry.entries.get(id);
                        log.warn("Invalid cosmetic '{}' in {}: {}. {}", id, file, error.message(),
                                previous == null ? "Skipping entry." : "Keeping previous definition.");
                        continue;
                    }
                    ((CosmeticArmorType) cosmetic).markConfigured();
                }
                if (PROVIDER == CosmeticProvider.Default.INSTANCE) cosmetic.markDefaultDefinition();
                loaded.put(cosmetic.getId(), cosmetic);
            } catch(Exception ex) {
                failed.add(id);
                complete = false;
                log.error("Unable to construct cosmetic for {}, skipping processing it.", id, ex);
            }
        }
        return complete;
    }

    public static void refreshPermissions() {
        final HMCCosmeticsPlugin instance = HMCCosmeticsPlugin.getInstance();
        for (Cosmetic cosmetic : Cosmetics.values()) {
            if (cosmetic.getPermission() == null) continue;
            if (instance.getServer().getPluginManager().getPermission(cosmetic.getPermission()) != null) continue;
            instance.getServer().getPluginManager().addPermission(new Permission(cosmetic.getPermission()));
        }
    }
}
