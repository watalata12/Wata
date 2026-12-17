package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
  entities = [WheelSessionEntity::class, SpinRecordEntity::class],
  version = 1,
  exportSchema = false,
)
abstract class WheelDatabase : RoomDatabase() {
  abstract fun wheelDao(): WheelDao

  companion object {
    @Volatile private var INSTANCE: WheelDatabase? = null

    fun getInstance(context: Context): WheelDatabase =
      INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: Room.databaseBuilder(
                context.applicationContext,
                WheelDatabase::class.java,
                "wheel_pulse.db",
              )
              .build()
              .also { INSTANCE = it }
        }
  }
}
