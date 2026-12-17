package com.example.data

import android.util.Log
import com.example.engine.WheelType

enum class OperationType(val value: String) {
  CREATE("create"),
  UPDATE("update"),
  DELETE("delete"),
  LIST("list"),
  GET("get"),
  WRITE("write"),
}

fun logStorageError(
  exception: Throwable,
  operationType: OperationType,
  path: String?,
): String {
  val message = exception.localizedMessage ?: exception.message ?: "Unknown storage error"
  Log.e("WheelPulseStorage", "Storage Error [$operationType at $path]: $message", exception)
  return message
}

data class WheelSessionSummary(
  val id: String,
  val name: String,
  val wheelType: WheelType,
  val isActive: Boolean,
  val isSimulationTest: Boolean,
  val createdAtMs: Long,
)
