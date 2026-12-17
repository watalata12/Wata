package com.example.data

import android.content.Context
import com.example.engine.CalibrationMode
import com.example.engine.CalibrationSimulator
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class WheelRepository(
  private val dao: WheelDao,
) {
  constructor(context: Context) : this(
    WheelDatabase.getInstance(context.applicationContext ?: context).wheelDao()
  )

  fun observeSessions(): Flow<List<WheelSessionSummary>> =
    dao.observeSessions().map { list -> list.map { it.toSummary() } }

  fun observeActiveSession(): Flow<WheelSessionSummary?> =
    dao.observeActiveSession().map { it?.toSummary() }

  fun observeSpinsForSession(sessionId: String): Flow<List<SpinObservation>> {
    val numericId = sessionId.toLongOrNull() ?: return flowOf(emptyList())
    return dao.observeSpinsForSession(numericId).map { list -> list.map { it.toObservation() } }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  fun observeActiveSpins(): Flow<List<SpinObservation>> =
    observeActiveSession().flatMapLatest { session ->
      if (session == null) {
        flowOf(emptyList())
      } else {
        observeSpinsForSession(session.id)
      }
    }

  suspend fun ensureActiveSession(): Result<String> =
    try {
      val activeId = dao.activateOrCreateDefault()
      Result.success(activeId.toString())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.WRITE, "wheel_sessions")
      Result.failure(e)
    }

  suspend fun createSession(name: String, wheelType: WheelType): Result<String> =
    try {
      val cleanName = name.trim().ifEmpty { "Table · Live Wheel" }.take(80)
      val newId =
        dao.insertSession(
          WheelSessionEntity(
            name = cleanName,
            wheelType = wheelType.name,
            isActive = true,
            isSimulationTest = false,
          )
        )
      dao.setActiveSession(newId)
      Result.success(newId.toString())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.CREATE, "wheel_sessions")
      Result.failure(e)
    }

  suspend fun selectSession(sessionId: String): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      dao.setActiveSession(numericId)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.UPDATE, "wheel_sessions/$sessionId")
      Result.failure(e)
    }

  suspend fun updateActiveWheelType(sessionId: String, wheelType: WheelType): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      dao.updateSessionWheelType(numericId, wheelType.name)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.UPDATE, "wheel_sessions/$sessionId")
      Result.failure(e)
    }

  suspend fun deleteSession(sessionId: String): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      dao.deleteSession(numericId)
      dao.activateOrCreateDefault()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.DELETE, "wheel_sessions/$sessionId")
      Result.failure(e)
    }

  suspend fun logSpin(
    sessionId: String,
    pocketId: Int,
    direction: SpinDirection,
    wheelRpm: Double? = null,
    ballLapMs: Double? = null,
  ): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      require(pocketId in 0..37) { "Pocket ID $pocketId out of valid range 0..37." }
      val validRpm = wheelRpm?.takeIf { it > 0.0 && it <= 120.0 }
      val validLap = ballLapMs?.takeIf { it > 0.0 && it <= 60_000.0 }

      dao.insertSpin(
        SpinRecordEntity(
          sessionId = numericId,
          pocketId = pocketId,
          direction = direction.name,
          wheelRpm = validRpm,
          ballLapMs = validLap,
          timestampMs = System.currentTimeMillis(),
        )
      )
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.CREATE, "spin_records")
      Result.failure(e)
    }

  suspend fun undoLastSpin(sessionId: String): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      dao.deleteLatestSpin(numericId)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.DELETE, "spin_records")
      Result.failure(e)
    }

  suspend fun clearSpins(sessionId: String): Result<Unit> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      dao.clearSpinsForSession(numericId)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.DELETE, "spin_records")
      Result.failure(e)
    }

  suspend fun importVisibleHistory(
    sessionId: String,
    newestFirstPocketIds: List<Int>,
    existingOldestFirst: List<SpinObservation>,
  ): Result<Int> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      val toAppend =
        computeNewSpinsToAppend(
          newestFirstPocketIds = newestFirstPocketIds,
          existingOldestFirst = existingOldestFirst.map { it.pocketId },
        ).filter { it in 0..37 }

      if (toAppend.isEmpty()) {
        Result.success(0)
      } else {
        val now = System.currentTimeMillis()
        val base = (now - toAppend.size * 1000L).coerceAtLeast(1L)
        val entities =
          toAppend.mapIndexed { idx, pocketId ->
            SpinRecordEntity(
              sessionId = numericId,
              pocketId = pocketId,
              direction = SpinDirection.CW.name,
              timestampMs = base + idx * 1000L,
            )
          }
        dao.insertSpins(entities)
        Result.success(toAppend.size)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.CREATE, "spin_records")
      Result.failure(e)
    }

  suspend fun createCalibrationTestSession(
    wheelType: WheelType,
    mode: CalibrationMode,
    spinCount: Int = 90,
  ): Result<String> =
    try {
      val label =
        when (mode) {
          CalibrationMode.PHYSICAL_TILT_SECTOR -> "[SIM TEST] Tilted Rotor · Sector Bias"
          CalibrationMode.DEALER_SIGNATURE -> "[SIM TEST] Dealer Release Signature"
        }
      val newId =
        dao.insertSession(
          WheelSessionEntity(
            name = label,
            wheelType = wheelType.name,
            isActive = true,
            isSimulationTest = true,
          )
        )
      dao.setActiveSession(newId)

      val clampedCount = spinCount.coerceIn(1, 200)
      val generated = CalibrationSimulator.generateSpins(wheelType, mode, clampedCount)
      val baseTime = (System.currentTimeMillis() - clampedCount * 15_000L).coerceAtLeast(1L)

      val entities =
        generated.mapIndexed { idx, obs ->
          SpinRecordEntity(
            sessionId = newId,
            pocketId = obs.pocketId.coerceIn(0, 37),
            direction = obs.direction.name,
            wheelRpm = obs.wheelRpm?.takeIf { it > 0.0 && it <= 120.0 },
            ballLapMs = obs.ballLapMs?.takeIf { it > 0.0 && it <= 60_000.0 },
            timestampMs = baseTime + idx * 15_000L,
          )
        }
      dao.insertSpins(entities)
      Result.success(newId.toString())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logStorageError(e, OperationType.CREATE, "wheel_sessions")
      Result.failure(e)
    }

  private fun WheelSessionEntity.toSummary(): WheelSessionSummary =
    WheelSessionSummary(
      id = id.toString(),
      name = name.ifBlank { "Table · Live Wheel" },
      wheelType = enumValues<WheelType>().firstOrNull { it.name == wheelType } ?: WheelType.EUROPEAN,
      isActive = isActive,
      isSimulationTest = isSimulationTest,
      createdAtMs = createdAtMs,
    )

  private fun SpinRecordEntity.toObservation(): SpinObservation =
    SpinObservation(
      id = id,
      pocketId = pocketId.coerceIn(0, 37),
      direction = enumValues<SpinDirection>().firstOrNull { it.name == direction } ?: SpinDirection.CW,
      wheelRpm = wheelRpm,
      ballLapMs = ballLapMs,
      timestampMs = timestampMs,
    )

  companion object {
    fun computeNewSpinsToAppend(
      newestFirstPocketIds: List<Int>,
      existingOldestFirst: List<Int>,
    ): List<Int> {
      if (newestFirstPocketIds.isEmpty()) return emptyList()
      val candidateOldestFirst = newestFirstPocketIds.reversed()
      if (existingOldestFirst.isEmpty()) return candidateOldestFirst

      val maxOverlap = minOf(existingOldestFirst.size, candidateOldestFirst.size)
      for (k in maxOverlap downTo 1) {
        val existingTail = existingOldestFirst.takeLast(k)
        val candidateHead = candidateOldestFirst.take(k)
        if (existingTail == candidateHead) {
          return candidateOldestFirst.drop(k)
        }
      }
      return candidateOldestFirst
    }
  }
}
