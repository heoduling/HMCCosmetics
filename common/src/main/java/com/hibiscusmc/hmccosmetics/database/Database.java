package com.hibiscusmc.hmccosmetics.database;

import com.hibiscusmc.hmccosmetics.HMCCosmeticsPlugin;
import com.hibiscusmc.hmccosmetics.config.section.DatabaseSettings;
import com.hibiscusmc.hmccosmetics.database.types.Data;
import com.hibiscusmc.hmccosmetics.database.types.MySQLData;
import com.hibiscusmc.hmccosmetics.database.types.NoneData;
import com.hibiscusmc.hmccosmetics.database.types.SQLiteData;
import com.hibiscusmc.hmccosmetics.database.types.SQLData;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;
import com.hibiscusmc.hmccosmetics.user.CosmeticUsers;
import com.hibiscusmc.hmccosmetics.util.MessagesUtil;
import com.hibiscusmc.hmccosmetics.util.ShutdownHandoff;
import lombok.Getter;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

public class Database {

    @Getter
    private static Data data;
    private static final MySQLData MYSQL_DATA = new MySQLData();
    private static final SQLiteData SQLITE_DATA = new SQLiteData();
    private static final NoneData NONE_DATA = new NoneData();
    private static final Map<CompletableFuture<?>, String> pendingOperations = new HashMap<>();
    private static final Map<String, CompletableFuture<Void>> accountWrites = new HashMap<>();
    private static CompletableFuture<Void> lastWrite = CompletableFuture.completedFuture(null);
    private static CompletableFuture<Void> priorHandoff = CompletableFuture.completedFuture(null);
    private static CompletableFuture<Void> closeFuture = new CompletableFuture<>();
    private static Throwable writeFailure;
    private static boolean closing;
    private static boolean closed;

    public Database() {
        CompletableFuture<Void> prior = ShutdownHandoff.awaitPrior();
        synchronized (Database.class) {
            closing = false;
            closed = false;
            pendingOperations.clear();
            accountWrites.clear();
            lastWrite = CompletableFuture.completedFuture(null);
            priorHandoff = prior;
            closeFuture = new CompletableFuture<>();
            writeFailure = null;
        }
        String databaseType = DatabaseSettings.getDatabaseType();
        data = SQLITE_DATA; // default to SQLite, then check if it's anything different
        switch (databaseType.toLowerCase()) {
            case "mysql":
                data = MYSQL_DATA;
                break;
            case "sqlite":
                // already the default
                break;
            case "none":
                data = NONE_DATA;
                MessagesUtil.sendDebugMessages("Database is set to none. Data will not be saved.", Level.WARNING);
                break;
            default:
                MessagesUtil.sendDebugMessages("Invalid database type. Defaulting to SQLite.", Level.WARNING);
        }
        MessagesUtil.sendDebugMessages("Database is " + data);

        setup();
    }

    public static void setup() {
        data.setup();
    }

    public static void save(CosmeticUser user) {
        data.save(user);
    }

    public static void save(Player player) {
        data.save(CosmeticUsers.getUser(player));
    }

    public static synchronized CompletableFuture<UserData> get(UUID uniqueId) {
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("Cosmetic database is closing"));
        // Writes already wait for the previous instance. Do not stall unrelated logins.
        CompletableFuture<Void> ready = accountWrites.getOrDefault(uniqueId.toString(), priorHandoff);
        CompletableFuture<UserData> read = ready.thenCompose(ignored -> {
            synchronized (Database.class) {
                if (closing) return CompletableFuture.failedFuture(
                    new IllegalStateException("Cosmetic database closed before login read"));
                return data.get(uniqueId);
            }
        });
        pendingOperations.put(read, "read " + uniqueId);
        read.whenComplete((result, error) -> {
            synchronized (Database.class) {
                pendingOperations.remove(read);
                closeIfIdle();
            }
        });
        return read;
    }

    /** Keep writes alive across plugin disable and close the connection after the last one. */
    public static CompletableFuture<Void> submitWrite(Runnable write) {
        return submitWrite("custom", write);
    }

    public static synchronized CompletableFuture<Void> submitWrite(String account, Runnable write) {
        if (closing) {
            IllegalStateException error = new IllegalStateException("Cosmetic database is closing");
            HMCCosmeticsPlugin.getInstance().getLogger().log(Level.SEVERE, "Rejected cosmetic database write for " + account, error);
            return CompletableFuture.failedFuture(error);
        }
        CompletableFuture<Void> result = lastWrite.handle((ignored, error) -> null)
            .thenCompose(ignored -> priorHandoff).thenRunAsync(write);
        lastWrite = result;
        if (!"custom".equals(account)) accountWrites.put(account, result);
        pendingOperations.put(result, "write " + account);
        result.whenComplete((ignored, error) -> {
            if (error != null) HMCCosmeticsPlugin.getInstance().getLogger().log(Level.SEVERE,
                "Unable to save cosmetic database data for " + account, error);
            synchronized (Database.class) {
                if (error != null && writeFailure == null) writeFailure = error;
                // Keep failed writes visible until superseded. Never clear a newer save.
                if (error == null) accountWrites.remove(account, result);
                pendingOperations.remove(result);
                closeIfIdle();
            }
        });
        return result;
    }

    public static void clearData(UUID uniqueId) {
        clearOffline(uniqueId);
    }

    /** Check and enqueue under the same lock used to admit a new login read. */
    public static synchronized CompletableFuture<Boolean> clearOffline(UUID uniqueId) {
        if (Bukkit.getPlayer(uniqueId) != null || CosmeticUsers.getUser(uniqueId) != null) {
            return CompletableFuture.completedFuture(false);
        }
        if (!(data instanceof SQLData sql)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Cosmetic storage is disabled"));
        }
        return sql.clearAsync(uniqueId).thenApply(ignored -> true);
    }

    public static synchronized CompletableFuture<Void> close() {
        closing = true;
        closeIfIdle();
        return closeFuture;
    }

    // Called only during server stop, outside the database monitor. Never wait for player cleanup.
    public static void awaitShutdown(CompletableFuture<Void> completion) {
        var logger = HMCCosmeticsPlugin.getInstance().getLogger();
        try {
            completion.get(30, TimeUnit.SECONDS);
            logger.info("Cosmetic database writes finished and connection closed.");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logger.log(Level.SEVERE, "Cosmetic database shutdown interrupted. " + pendingSummary(), ex);
        } catch (TimeoutException | ExecutionException ex) {
            logger.log(Level.SEVERE, "Cosmetic database shutdown failed. " + pendingSummary(), ex);
        }
    }

    private static synchronized String pendingSummary() {
        return "Pending operations: " + pendingOperations.size() + " " + pendingOperations.values();
    }

    private static void closeIfIdle() {
        if (closing && !closed && pendingOperations.isEmpty()) {
            closed = true;
            // JDBC close can block. Keep it outside the monitor and within the shutdown deadline.
            Data retiring = data;
            Throwable failedWrite = writeFailure;
            CompletableFuture<Void> completion = closeFuture;
            CompletableFuture.runAsync(() -> {
                if (retiring != null) retiring.close();
            }).whenComplete((ignored, error) -> {
                if (failedWrite != null && error != null) failedWrite.addSuppressed(error);
                Throwable failure = failedWrite != null ? failedWrite : error;
                if (failure == null) completion.complete(null);
                else completion.completeExceptionally(failure);
            });
        }
    }
}
