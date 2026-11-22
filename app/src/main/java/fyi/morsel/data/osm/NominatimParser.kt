package fyi.morsel.data.osm

import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class OsmResponseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The `address` object of a Nominatim `jsonv2` result, limited to the parts Morsel uses. */
data class NominatimAddress(
    val houseNumber: String? = null,
    val road: String? = null,
    val neighbourhood: String? = null,
    val suburb: String? = null,
    val quarter: String? = null,
    val cityDistrict: String? = null,
    val hamlet: String? = null,
    val village: String? = null,
    val town: String? = null,
    val city: String? = null,
    val municipality: String? = null,
    val county: String? = null,
    val state: String? = null,
    val country: String? = null
)

/** A raw Nominatim `jsonv2` result. Every field is optional because responses aren't trusted. */
data class NominatimPlace(
    val osmType: String? = null,
    val osmId: String? = null,
    val lat: String? = null,
    val lon: String? = null,
    val name: String? = null,
    val displayName: String? = null,
    val address: NominatimAddress? = null
)

/**
 * Parses Nominatim `jsonv2` responses from the JSON tree rather than reflective serializers, so unexpected
 * types or extra fields from a custom endpoint skip one result instead of failing the whole response.
 */
object NominatimParser {
    /** Valid results in response order, without duplicates. Malformed results are skipped. */
    fun parseSearch(body: String): List<OsmPlace> {
        val array = parseRoot(body) as? JsonArray ?: throw OsmResponseException("Search response is not an array")
        return array
            .mapNotNull { (it as? JsonObject)?.toNominatimPlace()?.toOsmPlace() }
            .distinctBy { it.osmType to it.osmId }
    }

    /** The place at the requested point, or null when there's nothing there (Nominatim's `error` reply). */
    fun parseReverse(body: String): OsmPlace? {
        val obj = parseRoot(body) as? JsonObject ?: throw OsmResponseException("Reverse response is not an object")
        if (obj.containsKey("error")) return null
        return obj.toNominatimPlace().toOsmPlace()
    }

    private fun parseRoot(body: String): JsonElement {
        if (body.length > OsmPolicy.MAX_RESPONSE_BYTES) throw OsmResponseException("Response is too large")
        return try {
            Json.parseToJsonElement(body)
        } catch (e: SerializationException) {
            throw OsmResponseException("Response is not valid JSON", e)
        }
    }

    private fun JsonObject.toNominatimPlace(): NominatimPlace = NominatimPlace(
        osmType = text("osm_type"),
        osmId = text("osm_id"),
        lat = text("lat"),
        lon = text("lon"),
        name = text("name"),
        displayName = text("display_name"),
        address = (this["address"] as? JsonObject)?.let { address ->
            NominatimAddress(
                houseNumber = address.text("house_number"),
                road = address.text("road"),
                neighbourhood = address.text("neighbourhood"),
                suburb = address.text("suburb"),
                quarter = address.text("quarter"),
                cityDistrict = address.text("city_district"),
                hamlet = address.text("hamlet"),
                village = address.text("village"),
                town = address.text("town"),
                city = address.text("city"),
                municipality = address.text("municipality"),
                county = address.text("county"),
                state = address.text("state"),
                country = address.text("country")
            )
        }
    )

    // Numbers and strings both come through as their text; Nominatim quotes lat/lon but not osm_id.
    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

/** Distills a raw result into a short label and compact address, or null if it isn't a usable place. */
internal fun NominatimPlace.toOsmPlace(): OsmPlace? {
    val type = osmType?.let(::parseOsmElementType) ?: return null
    val id = osmId?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val latitude = lat?.toDoubleOrNull()?.takeIf(OsmCoordinate::isValidLatitude) ?: return null
    val longitude = lon?.toDoubleOrNull()?.takeIf(OsmCoordinate::isValidLongitude) ?: return null

    val parts = address ?: NominatimAddress()
    val street = parts.road?.let { road -> listOfNotNull(parts.houseNumber, road).joinToString(" ") }
    val locality = parts.neighbourhood ?: parts.suburb ?: parts.quarter ?: parts.cityDistrict
    val settlement = parts.city ?: parts.town ?: parts.village ?: parts.hamlet ?: parts.municipality
    val region = if (settlement == null) parts.county ?: parts.state ?: parts.country else null

    // display_name lists every administrative level, so only its first segment is ever used as a label.
    val label = (name ?: street ?: locality ?: settlement ?: displayName?.substringBefore(',')?.trim())
        ?.takeIf { it.isNotEmpty() }
        ?.truncate(OsmPlace.MAX_LABEL_LENGTH)
        ?: return null

    val addressText = listOfNotNull(street, locality, settlement, region)
        .filterNot { it.equals(label, ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .take(MAX_ADDRESS_PARTS)
        .joinToString(", ")
        .takeIf { it.isNotEmpty() }
        ?.truncate(OsmPlace.MAX_ADDRESS_LENGTH)

    return OsmPlace(
        label = label,
        address = addressText,
        coordinate = OsmCoordinate(latitude, longitude),
        osmType = type,
        osmId = id
    )
}

private const val MAX_ADDRESS_PARTS = 3

private fun String.truncate(maxLength: Int): String {
    if (length <= maxLength) return this
    // Don't split a surrogate pair (e.g. an emoji) in half.
    val end = if (this[maxLength - 1].isHighSurrogate()) maxLength - 1 else maxLength
    return substring(0, end).trimEnd()
}
