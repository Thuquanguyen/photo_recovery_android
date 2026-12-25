package com.mobile.photo.recovery.io.meta

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import com.facebook.FacebookSdk
import com.facebook.appevents.AppEventsConstants
import com.facebook.appevents.AppEventsLogger
import com.google.android.gms.ads.AdValue
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.mobile.photo.recovery.io.BuildConfig

/**
 * Meta (Facebook) SDK: install attribution for Meta campaigns, plus the ad revenue Meta needs to
 * report ROAS.
 *
 * App id and client token come from gradle.properties (`meta.appId` / `meta.clientToken`) and can
 * be overridden from Remote Config. With an id in the build the SDK starts at once; without one it
 * waits for Remote Config, so a first open that never gets the config is not reported to Meta.
 * A remote id that differs from the running one is used from the next app start.
 *
 * Always off in debug builds, so test runs never reach the ad account.
 */
object MetaSetup {
    private const val TAG = "MetaSetup"
    private const val PREFS = "meta_remote_config"

    // Remote Config keys, also used as preference names. Unset switches count as true.
    private const val KEY_ENABLED = "meta_enabled"
    private const val KEY_AD_REVENUE = "meta_ad_revenue_enabled"
    private const val KEY_ADVERTISER_ID = "meta_advertiser_id_enabled"
    private const val KEY_APP_ID = "meta_app_id"
    private const val KEY_CLIENT_TOKEN = "meta_client_token"

    private val APP_ID_FORMAT = Regex("\\d{5,20}")

    /** Set once the SDK runs; the SDK can't be restarted with another id in the same process. */
    private var runningAppId: String? = null

    /** Null while Meta is off or ad revenue reporting is switched off. */
    @Volatile
    private var revenueLogger: AppEventsLogger? = null

    /** Starts with the Remote Config values saved by the previous run, else the build's own. */
    fun start(app: Application) {
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "Meta SDK off (debug build)")
            return
        }
        apply(app)
    }

    /** Main thread only. Saves the values for the next start and applies the switches now. */
    fun onRemoteConfig(app: Application, config: FirebaseRemoteConfig) {
        if (BuildConfig.DEBUG) return
        prefs(app).edit()
            .putBoolean(KEY_ENABLED, config.switch(KEY_ENABLED))
            .putBoolean(KEY_AD_REVENUE, config.switch(KEY_AD_REVENUE))
            .putBoolean(KEY_ADVERTISER_ID, config.switch(KEY_ADVERTISER_ID))
            .putString(KEY_APP_ID, config.getString(KEY_APP_ID).trim())
            .putString(KEY_CLIENT_TOKEN, config.getString(KEY_CLIENT_TOKEN).trim())
            .apply()
        apply(app)
    }

    private fun apply(app: Application) {
        val prefs = prefs(app)
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        try {
            if (!enabled) {
                revenueLogger = null
                if (runningAppId != null) FacebookSdk.setAutoLogAppEventsEnabled(false)
                Log.i(TAG, "Meta SDK off (Remote Config)")
                return
            }
            if (runningAppId == null && !launch(app, prefs)) return
            FacebookSdk.setAutoLogAppEventsEnabled(true)
            FacebookSdk.setAdvertiserIDCollectionEnabled(prefs.getBoolean(KEY_ADVERTISER_ID, true))
            revenueLogger =
                if (prefs.getBoolean(KEY_AD_REVENUE, true)) AppEventsLogger.newLogger(app) else null
        } catch (e: Exception) {
            Log.w(TAG, "Meta SDK failed, app continues without it", e)
        }
    }

    private fun launch(app: Application, prefs: SharedPreferences): Boolean {
        val remote = credentials(prefs.getString(KEY_APP_ID, ""), prefs.getString(KEY_CLIENT_TOKEN, ""))
        val (appId, clientToken) = remote
            ?: credentials(BuildConfig.META_APP_ID, BuildConfig.META_CLIENT_TOKEN)
            ?: run {
                Log.i(TAG, "Meta SDK waiting: no app id in the build or Remote Config")
                return false
            }
        FacebookSdk.setApplicationId(appId)
        FacebookSdk.setClientToken(clientToken)
        @Suppress("DEPRECATION") // FacebookInitProvider is removed in the manifest.
        FacebookSdk.sdkInitialize(app)
        // These two throw when called before sdkInitialize, and must be set before activateApp.
        FacebookSdk.setAutoLogAppEventsEnabled(true)
        FacebookSdk.setAdvertiserIDCollectionEnabled(prefs.getBoolean(KEY_ADVERTISER_ID, true))
        AppEventsLogger.activateApp(app)
        runningAppId = appId
        Log.i(TAG, "Meta SDK ready (app id from ${if (remote != null) "Remote Config" else "build"})")
        return true
    }

    /** Null unless both parts are usable: an id with another app's token would be rejected. */
    private fun credentials(appId: String?, clientToken: String?): Pair<String, String>? =
        if (appId != null && APP_ID_FORMAT.matches(appId) && !clientToken.isNullOrBlank()) {
            appId to clientToken
        } else {
            null
        }

    private fun FirebaseRemoteConfig.switch(key: String): Boolean {
        val value = getValue(key)
        if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_STATIC) return true
        return try {
            value.asBoolean()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "$key is not a boolean, using true")
            true
        }
    }

    private fun prefs(app: Application): SharedPreferences =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * One AdMob paid event = one AdImpression event; Meta asks for raw, unaggregated impressions.
     *
     * Not logged to Firebase here: once AdMob is linked to Firebase the ads SDK logs ad_impression
     * by itself, and a second copy would double the revenue.
     */
    fun onAdPaid(value: AdValue, adType: String) {
        val amount = value.valueMicros / 1_000_000.0
        if (BuildConfig.DEBUG) Log.d(TAG, "paid $adType $amount ${value.currencyCode}")
        val target = revenueLogger ?: return
        if (value.valueMicros <= 0L) return
        target.logEvent(
            AppEventsConstants.EVENT_NAME_AD_IMPRESSION,
            amount,
            Bundle().apply {
                putString(AppEventsConstants.EVENT_PARAM_CURRENCY, value.currencyCode)
                putString(AppEventsConstants.EVENT_PARAM_AD_TYPE, adType)
            },
        )
    }
}
