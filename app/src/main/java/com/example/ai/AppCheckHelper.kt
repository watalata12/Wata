package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

/**
 * Ensures FirebaseApp is initialized if google-services resources are bundled in the APK.
 * Returns true if a default FirebaseApp exists, or false if google-services.json was missing at build time.
 */
fun ensureFirebaseInitialized(context: Context): Boolean {
  val appContext = context.applicationContext ?: context
  if (FirebaseApp.getApps(appContext).isNotEmpty()) {
    return true
  }
  return try {
    val app = FirebaseApp.initializeApp(appContext)
    app != null || FirebaseApp.getApps(appContext).isNotEmpty()
  } catch (e: Exception) {
    Log.e(TAG, "FirebaseApp.initializeApp failed", e)
    false
  }
}

fun configureAppCheck(context: Context, intent: Intent?) {
  try {
    if (!ensureFirebaseInitialized(context)) {
      Log.e(TAG, "FirebaseApp could not initialize — google-services.json resources missing in APK.")
      return
    }

    if (BuildConfig.DEBUG) {
      val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
      val persistenceKey = FirebaseApp.getInstance().persistenceKey
      val prefs =
        context.getSharedPreferences(
          "$DEBUG_STORE_PREFIX$persistenceKey",
          Context.MODE_PRIVATE,
        )

      if (!debugToken.isNullOrEmpty()) {
        prefs.edit().putString(DEBUG_SECRET_KEY, debugToken).commit()
        Log.d(TAG, "App Check debug secret configured successfully.")
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
          DebugAppCheckProviderFactory.getInstance()
        )
        return
      }

      val savedSecret = prefs.getString(DEBUG_SECRET_KEY, null)
      if (!savedSecret.isNullOrEmpty()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
          DebugAppCheckProviderFactory.getInstance()
        )
        Log.d(TAG, "Using persisted App Check debug secret.")
        return
      }

      // Installed directly on a user device without an injected debug token:
      // use provisioned reCAPTCHA Enterprise site key so Firebase AI Logic attests cleanly.
      val siteKey = resolveRecaptchaSiteKey(context)
      if (siteKey.isNotBlank()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
          RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed for device build.")
      } else {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
          DebugAppCheckProviderFactory.getInstance()
        )
        Log.w(TAG, "No debug token or reCAPTCHA key; installed DebugAppCheckProviderFactory.")
      }
    } else {
      val siteKey = resolveRecaptchaSiteKey(context)
      if (siteKey.isNotBlank()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
          RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
      } else {
        Log.e(TAG, "recaptcha_site_key resource string is missing or blank.")
      }
    }
  } catch (e: Exception) {
    Log.e(TAG, "Failed to initialize Firebase App Check", e)
  }
}

private fun resolveRecaptchaSiteKey(context: Context): String {
  val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
  return if (resId != 0) context.getString(resId).trim() else ""
}
