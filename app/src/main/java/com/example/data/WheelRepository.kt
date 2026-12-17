package com.example.data

import android.content.Context
import com.example.R
import com.example.engine.CalibrationMode
import com.example.engine.CalibrationSimulator
import com.example.engine.SpinDirection
import com.example.engine.SpinObservation
import com.example.engine.WheelType
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class WheelRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    )
  )

  private fun requireUserId(): String {
    val uid = auth.currentUser?.uid
    if (uid.isNullOrBlank()) {
      throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }
    return uid
  }

  private fun sessionsCollection(userId: String) =
    db.collection("users").document(userId).collection("sessions")

  private fun spinsCollection(userId: String, sessionId: String) =
    sessionsCollection(userId).document(sessionId).collection("spins")

  fun observeSessions(userId: String): Flow<List<WheelSessionSummary>> = flow {
    if (userId.isBlank()) {
      emit(emptyList())
      return@flow
    }
    val path = "users/$userId/sessions"
    emitAll(
      sessionsCollection(userId)
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              FirestoreWheelSession::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .map { it.toSummary() }
            .sortedByDescending { it.createdAtMs }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == userId) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  fun observeActiveSession(userId: String): Flow<WheelSessionSummary?> =
    observeSessions(userId).map { sessions ->
      sessions.firstOrNull { it.isActive } ?: sessions.firstOrNull()
    }

  fun observeSpinsForSession(userId: String, sessionId: String): Flow<List<SpinObservation>> = flow {
    if (userId.isBlank() || sessionId.isBlank()) {
      emit(emptyList())
      return@flow
    }
    val path = "users/$userId/sessions/$sessionId/spins"
    emitAll(
      spinsCollection(userId, sessionId)
        .orderBy("timestampMs", Query.Direction.ASCENDING)
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              FirestoreSpinEntry::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .map { it.toObservation() }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == userId) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  fun observeActiveSpins(userId: String): Flow<List<SpinObservation>> =
    observeActiveSession(userId).flatMapLatest { session ->
      if (session == null) {
        flowOf(emptyList())
      } else {
        observeSpinsForSession(userId, session.id)
      }
    }

  suspend fun ensureActiveSession(): Result<String> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions"
    return try {
      val uid = requireUserId()
      path = "users/$uid/sessions"
      val snap = sessionsCollection(uid).get().await()
      val existing =
        snap.toObjects(
          FirestoreWheelSession::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )
      val currentActive = existing.firstOrNull { it.active }
      if (currentActive != null) {
        return Result.success(currentActive.id)
      }
      if (existing.isNotEmpty()) {
        val firstId = existing.first().id
        val docRef = sessionsCollection(uid).document(firstId)
        path = docRef.path
        docRef.update(mapOf("active" to true, "updatedAt" to FieldValue.serverTimestamp())).await()
        return Result.success(firstId)
      }

      val newRef = sessionsCollection(uid).document()
      path = newRef.path
      newRef
        .set(
          mapOf(
            "userId" to uid,
            "name" to "Table 1 · Live Wheel",
            "wheelType" to WheelType.EUROPEAN.name,
            "active" to true,
            "simulationTest" to false,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(newRef.id)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  suspend fun createSession(name: String, wheelType: WheelType): Result<String> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions"
    return try {
      val uid = requireUserId()
      val cleanName = name.trim().ifEmpty { "Wheel Session" }.take(80)
      val existing = sessionsCollection(uid).get().await()
      val newRef = sessionsCollection(uid).document()
      path = newRef.path

      val batch = db.batch()
      for (doc in existing.documents) {
        if (doc.getBoolean("active") == true) {
          batch.update(
            doc.reference,
            mapOf("active" to false, "updatedAt" to FieldValue.serverTimestamp()),
          )
        }
      }
      batch.set(
        newRef,
        mapOf(
          "userId" to uid,
          "name" to cleanName,
          "wheelType" to wheelType.name,
          "active" to true,
          "simulationTest" to false,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
      batch.commit().await()
      Result.success(newRef.id)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  suspend fun selectSession(sessionId: String): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val snap = sessionsCollection(uid).get().await()
      val batch = db.batch()
      for (doc in snap.documents) {
        val shouldBeActive = doc.id == sessionId
        if (doc.getBoolean("active") != shouldBeActive) {
          batch.update(
            doc.reference,
            mapOf("active" to shouldBeActive, "updatedAt" to FieldValue.serverTimestamp()),
          )
        }
      }
      batch.commit().await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun updateActiveWheelType(sessionId: String, wheelType: WheelType): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val docRef = sessionsCollection(uid).document(sessionId)
      path = docRef.path
      docRef
        .update(mapOf("wheelType" to wheelType.name, "updatedAt" to FieldValue.serverTimestamp()))
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun deleteSession(sessionId: String): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val sessionRef = sessionsCollection(uid).document(sessionId)
      path = sessionRef.path

      // Delete spin entries in batches before deleting session doc
      val spinDocs = spinsCollection(uid, sessionId).get().await().documents
      for (chunk in spinDocs.chunked(400)) {
        val batch = db.batch()
        chunk.forEach { batch.delete(it.reference) }
        batch.commit().await()
      }

      sessionRef.delete().await()
      ensureActiveSession().getOrThrow()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  suspend fun logSpin(
    sessionId: String,
    pocketId: Int,
    direction: SpinDirection,
    wheelRpm: Double? = null,
    ballLapMs: Double? = null,
  ): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId/spins"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      require(pocketId in 0..37) { "Pocket ID $pocketId out of valid range 0..37." }

      val docRef = spinsCollection(uid, sessionId).document()
      path = docRef.path
      val validRpm = wheelRpm?.takeIf { it > 0.0 && it <= 120.0 }
      val validLap = ballLapMs?.takeIf { it > 0.0 && it <= 60_000.0 }

      @Suppress("UNCHECKED_CAST")
      val payload =
        mapOf(
          "userId" to uid,
          "sessionId" to sessionId,
          "pocketId" to pocketId,
          "direction" to direction.name,
          "wheelRpm" to validRpm,
          "ballLapMs" to validLap,
          "timestampMs" to System.currentTimeMillis().coerceAtLeast(1L),
          "createdAt" to FieldValue.serverTimestamp(),
        ).filterValues { it != null } as Map<String, Any>

      docRef.set(payload).await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  suspend fun undoLastSpin(sessionId: String): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId/spins"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val latest =
        spinsCollection(uid, sessionId)
          .orderBy("timestampMs", Query.Direction.DESCENDING)
          .limit(1)
          .get()
          .await()
          .documents
          .firstOrNull()
      if (latest != null) {
        path = latest.reference.path
        latest.reference.delete().await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  suspend fun clearSpins(sessionId: String): Result<Unit> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId/spins"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val docs = spinsCollection(uid, sessionId).get().await().documents
      for (chunk in docs.chunked(400)) {
        val batch = db.batch()
        chunk.forEach { batch.delete(it.reference) }
        batch.commit().await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  suspend fun importVisibleHistory(
    sessionId: String,
    newestFirstPocketIds: List<Int>,
    existingOldestFirst: List<SpinObservation>,
  ): Result<Int> {
    val path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions/$sessionId/spins"
    return try {
      val uid = requireUserId()
      require(sessionId.isNotBlank()) { "Session ID must not be blank." }
      val toAppend =
        computeNewSpinsToAppend(
          newestFirstPocketIds = newestFirstPocketIds,
          existingOldestFirst = existingOldestFirst.map { it.pocketId },
        ).filter { it in 0..37 }

      if (toAppend.isEmpty()) return Result.success(0)

      val now = System.currentTimeMillis()
      val base = (now - toAppend.size * 1000L).coerceAtLeast(1L)
      val col = spinsCollection(uid, sessionId)
      for (chunk in toAppend.withIndex().chunked(400)) {
        val batch = db.batch()
        for ((idx, pocketId) in chunk) {
          val docRef = col.document()
          batch.set(
            docRef,
            mapOf(
              "userId" to uid,
              "sessionId" to sessionId,
              "pocketId" to pocketId,
              "direction" to SpinDirection.CW.name,
              "timestampMs" to base + idx * 1000L,
              "createdAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
        batch.commit().await()
      }
      Result.success(toAppend.size)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  suspend fun createCalibrationTestSession(
    wheelType: WheelType,
    mode: CalibrationMode,
    spinCount: Int = 90,
  ): Result<String> {
    var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/sessions"
    return try {
      val uid = requireUserId()
      val label =
        when (mode) {
          CalibrationMode.PHYSICAL_TILT_SECTOR -> "[SIM TEST] Tilted Rotor · Sector Bias"
          CalibrationMode.DEALER_SIGNATURE -> "[SIM TEST] Dealer Release Signature"
        }
      val existing = sessionsCollection(uid).get().await()
      val sessionRef = sessionsCollection(uid).document()
      path = sessionRef.path

      val batch = db.batch()
      for (doc in existing.documents) {
        if (doc.getBoolean("active") == true) {
          batch.update(
            doc.reference,
            mapOf("active" to false, "updatedAt" to FieldValue.serverTimestamp()),
          )
        }
      }
      batch.set(
        sessionRef,
        mapOf(
          "userId" to uid,
          "name" to label,
          "wheelType" to wheelType.name,
          "active" to true,
          "simulationTest" to true,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )

      val clampedCount = spinCount.coerceIn(1, 200)
      val generated = CalibrationSimulator.generateSpins(wheelType, mode, clampedCount)
      val baseTime = (System.currentTimeMillis() - clampedCount * 15_000L).coerceAtLeast(1L)
      val spinsCol = spinsCollection(uid, sessionRef.id)

      generated.forEachIndexed { idx, obs ->
        @Suppress("UNCHECKED_CAST")
        val payload =
          mapOf(
            "userId" to uid,
            "sessionId" to sessionRef.id,
            "pocketId" to obs.pocketId.coerceIn(0, 37),
            "direction" to obs.direction.name,
            "wheelRpm" to obs.wheelRpm?.takeIf { it > 0.0 && it <= 120.0 },
            "ballLapMs" to obs.ballLapMs?.takeIf { it > 0.0 && it <= 60_000.0 },
            "timestampMs" to baseTime + idx * 15_000L,
            "createdAt" to FieldValue.serverTimestamp(),
          ).filterValues { it != null } as Map<String, Any>
        batch.set(spinsCol.document(), payload)
      }

      batch.commit().await()
      Result.success(sessionRef.id)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  private fun FirestoreWheelSession.toSummary(): WheelSessionSummary =
    WheelSessionSummary(
      id = id,
      name = name.ifBlank { "Wheel Session" },
      wheelType = enumValues<WheelType>().firstOrNull { it.name == wheelType } ?: WheelType.EUROPEAN,
      isActive = active,
      isSimulationTest = simulationTest,
      createdAtMs = createdAt?.toDate()?.time ?: System.currentTimeMillis(),
    )

  private fun FirestoreSpinEntry.toObservation(): SpinObservation =
    SpinObservation(
      id = id.hashCode().toLong(),
      pocketId = pocketId.toInt().coerceIn(0, 37),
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
