package fyi.morsel.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import fyi.morsel.data.osm.LocationPrecision
import fyi.morsel.data.osm.OsmCoordinate
import java.time.Duration
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

sealed interface DeviceLocationResult {
    /** [precision] is [LocationPrecision.COARSE] when only approximate location was granted. */
    data class Found(val coordinate: OsmCoordinate, val precision: LocationPrecision) : DeviceLocationResult

    data object PermissionDenied : DeviceLocationResult

    data object LocationDisabled : DeviceLocationResult

    /** No fix arrived before the timeout. */
    data object Unavailable : DeviceLocationResult
}

/** Reads the device location once, only when the user asks. Fixes are never stored or tracked. */
fun interface DeviceLocationProvider {
    suspend fun currentLocation(): DeviceLocationResult
}

class AndroidDeviceLocationProvider(context: Context, private val timeout: Duration = DEFAULT_TIMEOUT) :
    DeviceLocationProvider {
    private val appContext = context.applicationContext

    // Permissions are checked at the top; the location picker requests them before calling this.
    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): DeviceLocationResult {
        val fine = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!fine && !isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return DeviceLocationResult.PermissionDenied
        }
        val manager = appContext.getSystemService(LocationManager::class.java)
            ?: return DeviceLocationResult.Unavailable
        if (!manager.isLocationEnabled) return DeviceLocationResult.LocationDisabled
        val provider = chooseProvider(manager, fine) ?: return DeviceLocationResult.LocationDisabled

        // Cancelling the caller (e.g. closing the picker) cancels the platform request too.
        val location = withTimeoutOrNull(timeout.toMillis()) {
            suspendCancellableCoroutine<Location?> { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                manager.getCurrentLocation(provider, signal, DirectExecutor) { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
            }
        } ?: return DeviceLocationResult.Unavailable

        if (!OsmCoordinate.isValidLatitude(location.latitude) || !OsmCoordinate.isValidLongitude(location.longitude)) {
            return DeviceLocationResult.Unavailable
        }
        return DeviceLocationResult.Found(
            coordinate = OsmCoordinate(location.latitude, location.longitude),
            precision = if (fine) LocationPrecision.FINE else LocationPrecision.COARSE
        )
    }

    private fun isGranted(permission: String): Boolean =
        appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun chooseProvider(manager: LocationManager, fine: Boolean): String? = when {
        // The fused provider coarsens fixes itself when only approximate location is granted.
        manager.hasProvider(LocationManager.FUSED_PROVIDER) &&
            manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER

        fine && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER

        manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER

        else -> null
    }

    private object DirectExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
