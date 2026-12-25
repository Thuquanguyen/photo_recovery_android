package com.mobile.photo.recovery.io.meta

import android.app.Application
import android.os.Bundle
import android.util.Log
import com.facebook.FacebookSdk
import com.facebook.appevents.AppEventsConstants
import com.facebook.appevents.AppEventsLogger
import com.google.android.gms.ads.AdValue
import com.mobile.photo.recovery.io.BuildConfig

/**
 * Meta (Facebook) SDK: install attribution for Meta campaigns, plus the ad revenue Meta needs to
 * report ROAS.
 *
 * Off when `meta.appId` / `meta.clientToken` are empty in gradle.properties, and in debug builds,
 * so test runs never reach the ad account.
 */
object MetaSetup {
    private const val TAG = "MetaSetup"

    @Volatile
    private var logger: AppEventsLogger? = null

    fun start(app: Application) {
        if (BuildConfig.DEBUG || BuildConfig.META_APP_ID.isBlank() || BuildConfig.META_CLIENT_TOKEN.isBlank()) {
            Log.i(TAG, "Meta SDK off (debug build or meta.appId / meta.clientToken not set)")
            return
        }
        try {
            FacebookSdk.setApplicationId(BuildConfig.META_APP_ID)
            FacebookSdk.setClientToken(BuildConfig.META_CLIENT_TOKEN)
            @Suppress("DEPRECATION") // FacebookInitProvider is removed in the manifest.
            FacebookSdk.sdkInitialize(app)
            // These two throw when called before sdkInitialize.
            FacebookSdk.setAutoLogAppEventsEnabled(true)
            FacebookSdk.setAdvertiserIDCollectionEnabled(true)
            AppEventsLogger.activateApp(app)
            logger = AppEventsLogger.newLogger(app)
            Log.i(TAG, "Meta SDK ready")
        } catch (e: Exception) {
            Log.w(TAG, "Meta SDK failed to start, app continues without it", e)
        }
    }

    /**
     * One AdMob paid event = one AdImpression event; Meta asks for raw, unaggregated impressions.
     *
     * Not logged to Firebase here: once AdMob is linked to Firebase the ads SDK logs ad_impression
     * by itself, and a second copy would double the revenue.
     */
    fun onAdPaid(value: AdValue, adType: String) {
        val amount = value.valueMicros / 1_000_000.0
        if (BuildConfig.DEBUG) Log.d(TAG, "paid $adType $amount ${value.currencyCode}")
        val target = logger ?: return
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
