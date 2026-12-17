package com.example.data

import com.example.engine.CalibrationMode
import com.example.engine.CalibrationSimulator
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

data class WheelSessionSummary(
  val id: Long,
  val name: String,
  val wheelType: WheelType,
  val isActive: Boolean,
  val isSimulationTest: Boolean,
  val createdAtMs: Long,
)

class WheelRepository(private val dao: WheelDao) {
  val sessions: Flow<List<WheelSessionSummary>> =
    dao.observeSessions().map { list -> list.map { it.toSummary() } }

  val activeSession: Flow<WheelSessionSummary?> =
    dao.observeActiveSession().map { it?.toSummary() }

  @OptIn(ExperimentalCoroutinesApi::class)
  val activeSpins: Flow<List<SpinObservation>> =
    dao.observeActiveSession().flatMapLatest { session ->
      if (session == null) {
        flowOf(emptyList())
      } else {
        dao.observeSpinsForSession(session.id).map { records ->
          records.map { it.toObservation() }
        }
      }
    }

  suspend fun ensureActiveSession(): Long = dao.activateOrCreateDefault()

  suspend fun createSession(name: String, wheelType: WheelType): Long {
    val id =
      dao.insertSession(
        WheelSessionEntity(
          name = name.trim().ifEmpty { "Wheel Session" },
          wheelType = wheelType.name,
          isActive = true,
          isSimulationTest = false,
        )
      )
    dao.setActiveSession(id)
    return id
  }

  suspend fun selectSession(sessionId: Long) {
    dao.setActiveSession(sessionId)
  }

  suspend fun updateActiveWheelType(sessionId: Long, wheelType: WheelType) {
    dao.updateSessionWheelType(sessionId, wheelType.name)
  }

  suspend fun deleteSession(sessionId: Long) {
    dao.deleteSession(sessionId)
    dao.activateOrCreateDefault()
  }

  suspend fun logSpin(
    sessionId: Long,
    pocketId: Int,
    direction: SpinDirection,
    wheelRpm: Double? = null,
    ballLapMs: Double? = null,
  ) {
    dao.insertSpin(
      SpinRecordEntity(
        sessionId = sessionId,
        pocketId = pocketId,
        direction = direction.name,
        wheelRpm = wheelRpm,
        ballLapMs = ballLapMs,
        timestampMs = System.currentTimeMillis(),
      )
    )
  }

  suspend fun undoLastSpin(sessionId: Long) {
    dao.deleteLatestSpin(sessionId)
  }

  suspend fun clearSpins(sessionId: Long) {
    dao.clearSpinsForSession(sessionId)
  }

  suspend fun importVisibleHistory(
    sessionId: Long,
    newestFirstPocketIds: List<Int>,
    existingOldestFirst: List<SpinObservation>,
  ): Int {
    val toAppend =
      computeNewSpinsToAppend(
        newestFirstPocketIds = newestFirstPocketIds,
        existingOldestFirst = existingOldestFirst.map { it.pocketId },
      )
    if (toAppend.isEmpty()) return 0
    val now = System.currentTimeMillis()
    val base = now - toAppend.size * 1000L
    val entities =
      toAppend.mapIndexed { idx, pocketId ->
        SpinRecordEntity(
          sessionId = sessionId,
          pocketId = pocketId,
          direction = SpinDirection.CW.name,
          timestampMs = base + idx * 1000L,
        )
      }
    dao.insertSpins(entities)
    return toAppend.size
  }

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

  suspend fun createCalibrationTestSession(
    wheelType: WheelType,
    mode: CalibrationMode,
    spinCount: Int = 90,
  ): Long {
    val label =
      when (mode) {
        CalibrationMode.PHYSICAL_TILT_SECTOR -> "[SIM TEST] Tilted Rotor · Sector Bias"
        CalibrationMode.DEALER_SIGNATURE -> "[SIM TEST] Dealer Release Signature"
      }
    val sessionId =
      dao.insertSession(
        WheelSessionEntity(
          name = label,
          wheelType = wheelType.name,
          isActive = true,
          isSimulationTest = true,
        )
      )
    dao.setActiveSession(sessionId)

    val generated = CalibrationSimulator.generateSpins(wheelType, mode, spinCount)
    val baseTime = System.currentTimeMillis() - spinCount * 15_000L
    val entities =
      generated.mapIndexed { idx, obs ->
        SpinRecordEntity(
          sessionId = sessionId,
          pocketId = obs.pocketId,
          direction = obs.direction.name,
          wheelRpm = obs.wheelRpm,
          ballLapMs = obs.ballLapMs,
          timestampMs = baseTime + idx * 15_000L,
        )
      }
    dao.insertSpins(entities)
    return sessionId
  }

  private fun WheelSessionEntity.toSummary(): WheelSessionSummary =
    WheelSessionSummary(
      id = id,
      name = name,
      wheelType = runCatching { WheelType.valueOf(wheelType) }.getOrDefault(WheelType.EUROPEAN),
      isActive = isActive,
      isSimulationTest = isSimulationTest,
      createdAtMs = createdAtMs,
    )

  private fun SpinRecordEntity.toObservation(): SpinObservation =
    SpinObservation(
      id = id,
      pocketId = pocketId,
      direction = runCatching { SpinDirection.valueOf(direction) }.getOrDefault(SpinDirection.CW),
      wheelRpm = wheelRpm,
      ballLapMs = ballLapMs,
      timestampMs = timestampMs,
    )
}
