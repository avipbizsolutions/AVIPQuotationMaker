package com.avip.quotationmaker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * The company's own staff may use the app only with location set to "Allow all the time", so the day's route
 * is recorded also while the phone is in the pocket. Founders and franchisees are not recorded and are not held.
 * The office setting "route_logging=off" lifts it for everyone.
 */
object LocationGate {
    fun always(c: Context): Boolean =
        RouteLog.locationGranted(c) && ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    /** True while this person must not use the app: recorded staff, told about the recording, without the permission. */
    fun blocked(c: Context): Boolean = RouteLog.enabled(c) && RouteLog.hasConsented(c) && !always(c)
}
