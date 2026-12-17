package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface WheelDao {
  @Query("SELECT * FROM wheel_sessions ORDER BY createdAtMs DESC")
  fun observeSessions(): Flow<List<WheelSessionEntity>>

  @Query("SELECT * FROM wheel_sessions ORDER BY isActive DESC, createdAtMs DESC LIMIT 1")
  fun observeActiveSession(): Flow<WheelSessionEntity?>

  @Query("SELECT * FROM wheel_sessions ORDER BY createdAtMs DESC")
  suspend fun getSessionsOnce(): List<WheelSessionEntity>

  @Query("SELECT * FROM spin_records WHERE sessionId = :sessionId ORDER BY timestampMs ASC, id ASC")
  fun observeSpinsForSession(sessionId: Long): Flow<List<SpinRecordEntity>>

  @Query("SELECT COUNT(*) FROM spin_records WHERE sessionId = :sessionId")
  fun observeSpinCount(sessionId: Long): Flow<Int>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertSession(session: WheelSessionEntity): Long

  @Query("UPDATE wheel_sessions SET isActive = CASE WHEN id = :sessionId THEN 1 ELSE 0 END")
  suspend fun setActiveSession(sessionId: Long)

  @Query("UPDATE wheel_sessions SET wheelType = :wheelType WHERE id = :sessionId")
  suspend fun updateSessionWheelType(sessionId: Long, wheelType: String)

  @Query("DELETE FROM wheel_sessions WHERE id = :sessionId")
  suspend fun deleteSession(sessionId: Long)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertSpin(spin: SpinRecordEntity): Long

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertSpins(spins: List<SpinRecordEntity>)

  @Query(
    "DELETE FROM spin_records WHERE id = (SELECT id FROM spin_records WHERE sessionId = :sessionId ORDER BY timestampMs DESC, id DESC LIMIT 1)"
  )
  suspend fun deleteLatestSpin(sessionId: Long)

  @Query("DELETE FROM spin_records WHERE id = :spinId")
  suspend fun deleteSpinById(spinId: Long)

  @Query("DELETE FROM spin_records WHERE sessionId = :sessionId")
  suspend fun clearSpinsForSession(sessionId: Long)

  @Transaction
  suspend fun activateOrCreateDefault(): Long {
    val all = getSessionsOnce()
    val existingActive = all.firstOrNull { it.isActive }
    if (existingActive != null) return existingActive.id
    if (all.isNotEmpty()) {
      setActiveSession(all.first().id)
      return all.first().id
    }
    val newId =
      insertSession(
        WheelSessionEntity(
          name = "Table 1 · Live Wheel",
          wheelType = com.example.engine.WheelType.EUROPEAN.name,
          isActive = true,
          isSimulationTest = false,
        )
      )
    setActiveSession(newId)
    return newId
  }
}
