package com.hibiscusmc.hmccosmetics.database.types;

import com.hibiscusmc.hmccosmetics.database.Database;
import com.hibiscusmc.hmccosmetics.cosmetic.Cosmetic;
import com.hibiscusmc.hmccosmetics.cosmetic.CosmeticSlot;
import com.hibiscusmc.hmccosmetics.database.UserData;
import com.hibiscusmc.hmccosmetics.user.CosmeticUser;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public abstract class SQLData extends Data {
    @Override
    @SuppressWarnings({"resource"}) // Duplicate is from deprecated InternalData
    public CompletableFuture<UserData> get(UUID uniqueId) {
        return CompletableFuture.supplyAsync(() -> {
            UserData data = new UserData(uniqueId);

            try (PreparedStatement preparedStatement = preparedStatement("SELECT * FROM COSMETICDATABASE WHERE UUID = ?;")){
                preparedStatement.setString(1, uniqueId.toString());
                try (ResultSet rs = preparedStatement.executeQuery()) {
                    if (rs.next()) {
                        String rawData = rs.getString("COSMETICS");
                        Map<CosmeticSlot, Map.Entry<Cosmetic, Integer>> cosmetics = deserializeData(rawData, data);
                        data.setCosmetics(cosmetics);
                    }
                }
            } catch (SQLException e) {
                // Only a successful query with no row represents a new player.
                throw new IllegalStateException("Unable to read cosmetics for " + uniqueId, e);
            }
            return data;
        });
    }

    @Override
    @SuppressWarnings("resource")
    public void save(CosmeticUser user) {
        String uniqueId = user.getUniqueId().toString();
        String serialized = serializeData(user);
        Runnable run = () -> {
            try (PreparedStatement preparedSt = preparedStatement("REPLACE INTO COSMETICDATABASE(UUID,COSMETICS) VALUES(?,?);")) {
                preparedSt.setString(1, uniqueId);
                preparedSt.setString(2, serialized);
                preparedSt.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        };
        Database.submitWrite(uniqueId, run);
    }

    @Override
    public void clear(UUID uniqueId) {
        clearAsync(uniqueId);
    }

    public CompletableFuture<Void> clearAsync(UUID uniqueId) {
        return Database.submitWrite(uniqueId.toString(), () -> {
            try (PreparedStatement statement = preparedStatement("DELETE FROM COSMETICDATABASE WHERE UUID=?;")) {
                statement.setString(1, uniqueId.toString());
                statement.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("Unable to clear cosmetics for " + uniqueId, e);
            }
        });
    }

    public abstract PreparedStatement preparedStatement(String query);
}
