package com.abdullah.phoneclone.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransferDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: TransferSessionEntity)

    @Query(
        """
        SELECT * FROM transfer_sessions
        WHERE deviceKey = :deviceKey
          AND isResumable = 1
          AND updatedAtMillis >= :minTimestamp
        ORDER BY updatedAtMillis DESC
        LIMIT 1
        """
    )
    suspend fun getLatestResumableSession(deviceKey: String, minTimestamp: Long): TransferSessionEntity?

    @Query(
        """
        UPDATE transfer_sessions
        SET isResumable = 0
        WHERE deviceKey = :deviceKey AND isResumable = 1
        """
    )
    suspend fun markDeviceSessionsNonResumable(deviceKey: String)

    @Query("SELECT * FROM transfer_sessions ORDER BY updatedAtMillis DESC LIMIT 60")
    fun observeHistory(): Flow<List<TransferSessionEntity>>

    @Query("DELETE FROM transfer_sessions WHERE sessionId = :sessionId")
    suspend fun deleteSessionById(sessionId: String)

    @Query("DELETE FROM transfer_sessions")
    suspend fun clearAllSessions()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCompletedItems(items: List<CompletedTransferItemEntity>)

    @Query(
        """
        SELECT itemKey FROM completed_transfer_items
        WHERE deviceKey = :deviceKey AND itemType = :itemType
        """
    )
    suspend fun getCompletedItemKeys(deviceKey: String, itemType: String): List<String>

    @Query("DELETE FROM completed_transfer_items WHERE deviceKey = :deviceKey")
    suspend fun clearCompletedItemsForDevice(deviceKey: String)

    @Query("DELETE FROM completed_transfer_items WHERE completedAtMillis < :minTimestamp")
    suspend fun pruneOldCompletedItems(minTimestamp: Long)
}
