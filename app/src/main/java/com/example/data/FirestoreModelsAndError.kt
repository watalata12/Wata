package com.example.data

import android.util.Log
import androidx.annotation.Keep
import com.example.engine.WheelType
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType(val value: String) {
  CREATE("create"),
  UPDATE("update"),
  DELETE("delete"),
  LIST("list"),
  GET("get"),
  WRITE("write"),
}

fun handleFirestoreError(
  exception: Throwable,
  operationType: OperationType,
  path: String?,
): String {
  val causes = generateSequence(exception) { it.cause }
  val rootError =
    causes.firstOrNull { it is FirebaseFirestoreException }
      ?: causes.firstOrNull { it !is CancellationException }
      ?: exception

  val currentUser = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()

  val providerInfoList =
    currentUser?.providerData?.map { provider ->
      JSONObject().apply {
        put("providerId", provider.providerId)
        put("email", provider.email)
      }
    } ?: emptyList()

  val authInfoJson =
    JSONObject().apply {
      put("userId", currentUser?.uid)
      put("email", currentUser?.email)
      put("emailVerified", currentUser?.isEmailVerified)
      put("tenantId", currentUser?.tenantId)
      put("providerInfo", JSONArray(providerInfoList))
    }

  val errorInfoJson =
    JSONObject().apply {
      put("error", rootError.message ?: rootError.toString())
      put("operationType", operationType.value)
      put("path", path)
      put("authInfo", authInfoJson)
    }

  val jsonString = errorInfoJson.toString()
  Log.e("FirestoreError", "Firestore Error: $jsonString")
  return jsonString
}

@Keep
@IgnoreExtraProperties
data class FirestoreWheelSession(
  @DocumentId val id: String = "",
  val userId: String = "",
  val name: String = "",
  val wheelType: String = WheelType.EUROPEAN.name,
  val active: Boolean = false,
  val simulationTest: Boolean = false,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FirestoreSpinEntry(
  @DocumentId val id: String = "",
  val userId: String = "",
  val sessionId: String = "",
  val pocketId: Long = 0L,
  val direction: String = "CW",
  val wheelRpm: Double? = null,
  val ballLapMs: Double? = null,
  val timestampMs: Long = 0L,
  @ServerTimestamp val createdAt: Timestamp? = null,
)

data class WheelSessionSummary(
  val id: String,
  val name: String,
  val wheelType: WheelType,
  val isActive: Boolean,
  val isSimulationTest: Boolean,
  val createdAtMs: Long,
)
