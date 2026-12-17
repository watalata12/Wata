package com.example.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.engine.SpinDirection
import com.example.engine.WheelType

@Entity(tableName = "wheel_sessions")
data class WheelSessionEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val name: String,
  val wheelType: String = WheelType.EUROPEAN.name,
  val isActive: Boolean = false,
  val isSimulationTest: Boolean = false,
  val createdAtMs: Long = System.currentTimeMillis(),
)

@Entity(
  tableName = "spin_records",
  foreignKeys =
    [
      ForeignKey(
        entity = WheelSessionEntity::class,
        parentColumns = ["id"],
        childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
      )
    ],
  indices = [Index(value = ["sessionId"])],
)
data class SpinRecordEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val sessionId: Long,
  val pocketId: Int,
  val direction: String = SpinDirection.CW.name,
  val wheelRpm: Double? = null,
  val ballLapMs: Double? = null,
  val timestampMs: Long = System.currentTimeMillis(),
)
