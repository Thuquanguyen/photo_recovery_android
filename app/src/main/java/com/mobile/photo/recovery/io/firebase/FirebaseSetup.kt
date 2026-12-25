package com.mobile.photo.recovery.io.firebase

import android.app.Application
import android.util.Log
import com.appadskit.AdsKit
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import com.mobile.photo.recovery.io.BuildConfig
import com.mobile.photo.recovery.io.meta.MetaSetup
import org.json.JSONObject

/**
 * Analytics + Crashlytics (release builds only, so test runs don't pollute the reports) and the
 * remote ads scenario: Remote Config key [ADS_CONFIG_KEY] holds the same JSON as
 * assets/ads_config_android.json and overrides it.
 *
 * The bundled JSON stays in force when the key is empty, malformed or incomplete.
 *
 * The `meta_*` keys are handed to [MetaSetup].
 */
object FirebaseSetup {
    const val ADS_CONFIG_KEY = "ads_config_android"

    private const val TAG = "FirebaseSetup"
    private const val FETCH_TIMEOUT_SECONDS = 8L
    private const val RELEASE_FETCH_INTERVAL_SECONDS = 3_600L

    // AdsConfig treats a placement it can't find as enabled, so a JSON that lacks a section
    // would switch those ads on. Such a JSON is rejected as a whole.
    private val REQUIRED_SECTIONS = listOf("Open", "Inter", "Rewarded", "Native", "Banner")

    fun start(app: Application) {
        val collect = !BuildConfig.DEBUG
        FirebaseAnalytics.getInstance(app).setAnalyticsCollectionEnabled(collect)
        FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(collect)
        loadRemoteConfig(app)
    }

    private fun loadRemoteConfig(app: Application) {
        val remoteConfig = FirebaseRemoteConfig.getInstance()
        remoteConfig.setConfigSettingsAsync(
            FirebaseRemoteConfigSettings.Builder()
                .setFetchTimeoutInSeconds(FETCH_TIMEOUT_SECONDS)
                .setMinimumFetchIntervalInSeconds(
                    if (BuildConfig.DEBUG) 0L else RELEASE_FETCH_INTERVAL_SECONDS,
                )
                .build(),
        )
        // Last activated values first (works offline), then whatever the server has now.
        remoteConfig.ensureInitialized().addOnCompleteListener {
            applyConfig(app, remoteConfig, "cached")
            remoteConfig.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    applyConfig(app, remoteConfig, "fetched")
                } else {
                    Log.w(TAG, "Remote Config fetch failed, keeping current config", task.exception)
                }
            }
        }
    }

    private fun applyConfig(app: Application, remoteConfig: FirebaseRemoteConfig, source: String) {
        MetaSetup.onRemoteConfig(app, remoteConfig)
        applyAdsJson(remoteConfig.getString(ADS_CONFIG_KEY).trim(), source)
    }

    private fun applyAdsJson(raw: String, source: String) {
        if (raw.isEmpty()) {
            Log.i(TAG, "ads config ($source): not set on Firebase, using bundled JSON")
            return
        }
        try {
            val root = JSONObject(raw)
            val missing = REQUIRED_SECTIONS.filter { root.optJSONArray(it) == null }
            require(missing.isEmpty()) { "missing sections $missing" }
            AdsKit.applyRemoteJson(raw)
            Log.i(TAG, "ads config ($source): applied from Remote Config")
        } catch (e: Exception) {
            Log.w(TAG, "ads config ($source): rejected, keeping current one", e)
            FirebaseCrashlytics.getInstance().recordException(e)
        }
    }
}
