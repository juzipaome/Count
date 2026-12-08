package dev.count.ledger.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.count.ledger.data.BillLocation
import dev.count.ledger.data.isNearBillTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.resume

internal fun Context.hasLocationPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.hasForegroundLocation(): Boolean =
    hasLocationPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ||
        hasLocationPermission(Manifest.permission.ACCESS_FINE_LOCATION)

internal data class BillLocationFix(val place: BillLocation, val measuredAt: Long)

private val legacyGeocoder = Dispatchers.IO.limitedParallelism(1)

internal suspend fun <T : Any> selectBillLocation(
    providers: List<String>,
    timeoutMillis: Long,
    read: suspend (String) -> T?,
    isPreferred: (T) -> Boolean,
): T? {
    var fallback: T? = null
    return withTimeoutOrNull(timeoutMillis) {
        coroutineScope {
            val results = Channel<T?>(providers.size)
            val requests = providers.map { provider -> launch { results.send(read(provider)) } }
            try {
                repeat(requests.size) {
                    val candidate = results.receive() ?: return@repeat
                    if (isPreferred(candidate)) return@coroutineScope candidate
                    if (fallback == null) fallback = candidate
                }
                fallback
            } finally {
                requests.forEach { it.cancel() }
            }
        }
    } ?: fallback
}

internal class BillLocationSource(private val context: Context) {
    private data class Candidate(val point: Location, val measuredAt: Long, val precise: Boolean)

    suspend fun locate(
        occurredAt: Long? = null,
        background: Boolean = false,
        onFix: suspend (BillLocationFix) -> Unit,
    ): String? {
        if (!context.hasForegroundLocation() ||
            background && !context.hasLocationPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) return "请允许位置权限"
        val manager = context.getSystemService(LocationManager::class.java)
            ?: return "设备暂不支持定位"
        if (!manager.isLocationEnabled) return "请打开系统定位"
        val fine = context.hasLocationPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val providers = manager.getProviders(true).filter {
            it == "fused" || it == LocationManager.NETWORK_PROVIDER ||
                fine && it == LocationManager.GPS_PROVIDER
        }
        if (providers.isEmpty()) return "当前没有可用的定位服务"

        fun validate(point: Location): Candidate? {
            val ageNanos = SystemClock.elapsedRealtimeNanos() - point.elapsedRealtimeNanos
            val measuredAt = System.currentTimeMillis() - ageNanos / 1_000_000
            if (ageNanos !in 0L..30_000_000_000L ||
                occurredAt != null && !isNearBillTime(measuredAt, occurredAt) ||
                point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0
            ) return null
            return Candidate(point, measuredAt, fine && point.hasAccuracy() && point.accuracy in 0f..200f)
        }

        val candidate = selectBillLocation(providers, 5_000, read = { provider ->
            currentLocation(manager, provider)?.let(::validate)
                ?: awaitValidUpdate(manager, provider, ::validate)
        }, isPreferred = { !fine || it.precise })
        if (!context.hasForegroundLocation() ||
            background && !context.hasLocationPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) return "请允许位置权限"
        val (point, measuredAt, eligibleForPrecise) = candidate ?: return "暂时无法获取位置，可重试或手动填写"
        val precise = eligibleForPrecise && context.hasLocationPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val coordinates = if (precise) BillLocation(latitude = point.latitude, longitude = point.longitude) else null
        coordinates?.let { onFix(BillLocationFix(it, measuredAt)) }
        val address = reverseGeocode(point)
        val label = if (precise) {
            address?.takeIf { it.maxAddressLineIndex >= 0 }?.getAddressLine(0)
        } else {
            listOfNotNull(address?.subAdminArea, address?.locality).distinct().joinToString(" ")
        }?.trim()?.takeIf(String::isNotEmpty)
        if (label != null) {
            val name = if (precise) address?.featureName?.trim()?.takeIf {
                it.isNotEmpty() && it != label && it != address.thoroughfare &&
                    it != address.subThoroughfare && !it.all(Char::isDigit)
            } else null
            onFix(BillLocationFix((coordinates ?: BillLocation()).copy(name = name, address = label), measuredAt))
        }
        return if (label != null || coordinates != null) null else "暂时无法获取地点，可手动填写"
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(manager: LocationManager, provider: String): Location? =
        try {
            suspendCancellableCoroutine { continuation ->
                val cancellation = CancellationSignal()
                continuation.invokeOnCancellation { cancellation.cancel() }
                manager.getCurrentLocation(provider, cancellation, context.mainExecutor) { point ->
                    if (continuation.isActive) continuation.resume(point)
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    @SuppressLint("MissingPermission")
    private suspend fun awaitValidUpdate(
        manager: LocationManager,
        provider: String,
        validate: (Location) -> Candidate?,
    ): Candidate? = withContext(Dispatchers.Main.immediate) {
        var listener: LocationListener? = null
        try {
            suspendCancellableCoroutine { continuation ->
                val updates = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        val candidate = validate(location) ?: return
                        if (continuation.isActive) continuation.resume(candidate)
                    }

                    override fun onProviderDisabled(provider: String) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                manager.requestLocationUpdates(provider, 0L, 0f, context.mainExecutor, updates)
                listener = updates
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            listener?.let(manager::removeUpdates)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun reverseGeocode(point: Location): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context)
        return try {
            withTimeoutOrNull(3_000) {
                if (Build.VERSION.SDK_INT >= 33) {
                    suspendCancellableCoroutine { continuation ->
                        geocoder.getFromLocation(point.latitude, point.longitude, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (continuation.isActive) continuation.resume(addresses.firstOrNull())
                            }
                            override fun onError(errorMessage: String?) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        })
                    }
                } else {
                    val result = CompletableDeferred<Address?>()
                    // The pre-33 platform call has no cancellation API.
                    legacyGeocoder.dispatch(kotlin.coroutines.EmptyCoroutineContext) {
                        if (result.isActive) result.complete(runCatching {
                            geocoder.getFromLocation(point.latitude, point.longitude, 1)?.firstOrNull()
                        }.getOrNull())
                    }
                    try {
                        result.await()
                    } finally {
                        result.cancel()
                    }
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
