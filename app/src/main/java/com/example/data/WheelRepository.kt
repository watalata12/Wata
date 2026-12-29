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
    isStatsGrid: Boolean = false,
  ): Result<Int> =
    try {
      val numericId = sessionId.toLongOrNull() ?: error("Invalid session ID $sessionId")
      val merge =
        computeHistoryMerge(
          newestFirstPocketIds = newestFirstPocketIds,
          existingOldestFirst = existingOldestFirst.map { it.pocketId },
          isStatsGrid = isStatsGrid,
        )
      val toPrepend = merge.prependOldestFirst.filter { it in 0..37 }
      val toAppend = merge.appendOldestFirst.filter { it in 0..37 }

      if (toPrepend.isEmpty() && toAppend.isEmpty()) {
        Result.success(0)
      } else {
        val entities = mutableListOf<SpinRecordEntity>()
        val now = System.currentTimeMillis()
        if (toPrepend.isNotEmpty()) {
          val earliestExistingTs = existingOldestFirst.firstOrNull()?.timestampMs ?: now
          val prependBase = (earliestExistingTs - toPrepend.size * 1000L).coerceAtLeast(1L)
          toPrepend.forEachIndexed { idx, pocketId ->
            entities.add(
              SpinRecordEntity(
                sessionId = numericId,
                pocketId = pocketId,
                direction = SpinDirection.CW.name,
                timestampMs = prependBase + idx * 1000L,
              )
            )
          }
        }
        if (toAppend.isNotEmpty()) {
          val latestExistingTs = existingOldestFirst.lastOrNull()?.timestampMs ?: 0L
          val appendBase = maxOf(now - toAppend.size * 1000L, latestExistingTs + 1000L).coerceAtLeast(1L)
          toAppend.forEachIndexed { idx, pocketId ->
            entities.add(
              SpinRecordEntity(
                sessionId = numericId,
                pocketId = pocketId,
                direction = SpinDirection.CW.name,
                timestampMs = appendBase + idx * 1000L,
              )
            )
          }
        }
        dao.insertSpins(entities)
        Result.success(entities.size)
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

  data class HistoryMergeResult(
    val prependOldestFirst: List<Int>,
    val appendOldestFirst: List<Int>,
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

    /**
     * Merges a visible history window (newest-first) against existing DB spins (oldest-first).
     * Handles:
     * 1) Full containment (top bar subset opened into LAST 500, or re-scanning already-saved rows)
     * 2) Newer live hits overlapping existing tail (append)
     * 3) Older scrolled LAST 500 rows overlapping existing head (prepend)
     * 4) Fuzzy 8-spin anchor alignment across slightly faded scrolled edges
     * 5) Unrelated older scrolled pages (prepend so the newest spins stay anchored at the end)
     */
    fun computeHistoryMerge(
      newestFirstPocketIds: List<Int>,
      existingOldestFirst: List<Int>,
      isStatsGrid: Boolean = false,
    ): HistoryMergeResult {
      if (newestFirstPocketIds.isEmpty()) return HistoryMergeResult(emptyList(), emptyList())
      val candidate = newestFirstPocketIds.reversed()
      if (existingOldestFirst.isEmpty()) return HistoryMergeResult(emptyList(), candidate)

      // 1a. Existing already contains the entire visible candidate window -> nothing new to add
      if (findSublistIndex(existingOldestFirst, candidate) >= 0) {
        return HistoryMergeResult(emptyList(), emptyList())
      }

      // 1b. Candidate wraps all existing spins (e.g. live 11-spin strip expanded into LAST 500 grid)
      val existingInsideCandidate = findSublistIndex(candidate, existingOldestFirst)
      if (existingInsideCandidate >= 0) {
        return HistoryMergeResult(
          prependOldestFirst = candidate.subList(0, existingInsideCandidate),
          appendOldestFirst = candidate.subList(existingInsideCandidate + existingOldestFirst.size, candidate.size),
        )
      }

      val maxOverlap = minOf(existingOldestFirst.size, candidate.size)
      val minExactOverlap =
        when {
          isStatsGrid -> minOf(6, maxOverlap).coerceAtLeast(3)
          maxOverlap >= 2 -> 2
          else -> 1
        }

      // 2. Live-head overlap: candidate overlaps the newest tail of existing -> append newer spins
      for (k in maxOverlap downTo minExactOverlap) {
        if (existingOldestFirst.takeLast(k) == candidate.take(k)) {
          return HistoryMergeResult(emptyList(), candidate.drop(k))
        }
      }

      // 3. Scroll-down backfill: candidate overlaps the oldest head of existing -> prepend older spins
      val minBackfillOverlap = if (isStatsGrid) minOf(6, maxOverlap).coerceAtLeast(3) else minOf(3, maxOverlap)
      if (minBackfillOverlap >= 2) {
        for (k in maxOverlap downTo minBackfillOverlap) {
          if (candidate.takeLast(k) == existingOldestFirst.take(k)) {
            return HistoryMergeResult(candidate.dropLast(k), emptyList())
          }
        }
      }

      // 4. Fuzzy 8-spin anchor alignment for faded/semi-transparent scroll boundaries
      if (isStatsGrid && candidate.size >= 12 && existingOldestFirst.size >= 12) {
        val anchorLen = 8
        for (candIdx in (candidate.size - anchorLen) downTo 0) {
          val anchor = candidate.subList(candIdx, candIdx + anchorLen)
          val existIdx = findSublistIndex(existingOldestFirst, anchor)
          if (existIdx >= 0) {
            val missingBefore = (candIdx - existIdx).coerceAtLeast(0)
            val missingAfter =
              ((candidate.size - candIdx) - (existingOldestFirst.size - existIdx)).coerceAtLeast(0)
            val prepend = if (missingBefore > 0) candidate.subList(0, missingBefore) else emptyList()
            val append =
              if (missingAfter > 0) candidate.subList(candidate.size - missingAfter, candidate.size)
              else emptyList()
            return HistoryMergeResult(prepend, append)
          }
        }
      }

      // 5. No exact overlap:
      // - On a scrolled LAST 500 grid, prepend the older non-overlapping chunk.
      // - On a live table strip, ignore transient 1-chip OCR flickers that closely match the
      //   recent tail instead of dumping duplicate copies of the same 10 numbers into history!
      return if (isStatsGrid) {
        HistoryMergeResult(candidate, emptyList())
      } else {
        val recentTail = existingOldestFirst.takeLast(maxOf(candidate.size + 4, 14))
        val isFlickerOfExisting =
          existingOldestFirst.size >= 3 &&
            candidate.size >= 3 &&
            subsequenceMatchRatio(candidate, recentTail) >= 0.55
        if (isFlickerOfExisting) {
          HistoryMergeResult(emptyList(), emptyList())
        } else {
          HistoryMergeResult(emptyList(), candidate)
        }
      }
    }

    private fun subsequenceMatchRatio(candidate: List<Int>, reference: List<Int>): Double {
      if (candidate.isEmpty() || reference.isEmpty()) return 0.0
      var refIdx = 0
      var matched = 0
      for (tok in candidate) {
        var found = -1
        for (j in refIdx until reference.size) {
          if (reference[j] == tok) {
            found = j
            break
          }
        }
        if (found >= 0) {
          matched++
          refIdx = found + 1
        }
      }
      return matched.toDouble() / candidate.size.toDouble()
    }

    private fun findSublistIndex(haystack: List<Int>, needle: List<Int>): Int {
      if (needle.isEmpty() || needle.size > haystack.size) return -1
      val limit = haystack.size - needle.size
      for (i in 0..limit) {
        var matched = true
        for (j in needle.indices) {
          if (haystack[i + j] != needle[j]) {
            matched = false
            break
          }
        }
        if (matched) return i
      }
      return -1
    }
  }
}
