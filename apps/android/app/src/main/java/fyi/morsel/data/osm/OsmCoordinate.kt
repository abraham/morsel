package fyi.morsel.data.osm

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.LocationSource
import java.math.BigDecimal
import java.math.RoundingMode

/** How precise a device location fix is, which bounds how precisely it may be sent to a geocoder. */
enum class LocationPrecision(val decimalPlaces: Int, val reverseZoom: Int) {
    /** ~1.1 m; reverse geocodes down to individual buildings. */
    FINE(decimalPlaces = 5, reverseZoom = 18),

    /** ~11 m; reverse geocodes to the neighbourhood, matching an approximate-only location grant. */
    COARSE(decimalPlaces = 4, reverseZoom = 14)
}

/** A WGS84 coordinate. Construction fails for non-finite or out-of-range values. */
data class OsmCoordinate(val latitude: Double, val longitude: Double) {
    init {
        require(isValidLatitude(latitude)) { "Latitude must be within -90..90 (got $latitude)" }
        require(isValidLongitude(longitude)) { "Longitude must be within -180..180 (got $longitude)" }
    }

    /** Rounds to [precision] so a request never reveals more than the location fix supports. */
    fun rounded(precision: LocationPrecision): OsmCoordinate = OsmCoordinate(
        latitude = round(latitude, precision.decimalPlaces),
        longitude = round(longitude, precision.decimalPlaces)
    )

    /** Locale-independent label such as `37.7749, -122.4194`, used when a dropped pin has no place name. */
    fun displayLabel(): String =
        "${formatDegrees(latitude, DISPLAY_DECIMALS)}, ${formatDegrees(longitude, DISPLAY_DECIMALS)}"

    fun toPinLocation(label: String? = null): EntryLocation = EntryLocation(
        label = label?.trim()?.takeIf { it.isNotEmpty() } ?: displayLabel(),
        latitude = latitude,
        longitude = longitude,
        source = LocationSource.OSM_MAP_PIN
    )

    companion object {
        private const val DISPLAY_DECIMALS = 5

        fun isValidLatitude(value: Double): Boolean = value.isFinite() && value in -90.0..90.0

        fun isValidLongitude(value: Double): Boolean = value.isFinite() && value in -180.0..180.0

        /** Plain decimal text (no exponent, no trailing zeros, always `.`), safe for URLs in any locale. */
        internal fun formatDegrees(value: Double, decimals: Int): String =
            BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

        // BigDecimal.valueOf goes through Double.toString, avoiding binary artifacts like 37.756449999.
        private fun round(value: Double, decimals: Int): Double =
            BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP).toDouble()
    }
}
