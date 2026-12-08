package dev.count.ledger.data

data class BillLocation(
    val name: String? = null,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
) {
    fun normalized(): BillLocation? {
        require((latitude == null) == (longitude == null)) { "地点经纬度必须成对保存" }
        require(latitude == null || latitude in -90.0..90.0) { "纬度无效" }
        require(longitude == null || longitude in -180.0..180.0) { "经度无效" }
        return copy(name = name?.trim()?.takeIf(String::isNotEmpty),
            address = address?.trim()?.takeIf(String::isNotEmpty)).takeUnless { it == BillLocation() }
    }

    fun label(): String? {
        val placeName = name?.trim()?.takeIf(String::isNotEmpty)
        val placeAddress = address?.trim()?.takeIf(String::isNotEmpty)
        if (placeName != null && placeAddress?.contains(placeName, ignoreCase = true) == true) {
            return placeAddress
        }
        return listOfNotNull(placeName, placeAddress).joinToString(" · ").ifEmpty {
            if (latitude != null && longitude != null) "已记录坐标" else return null
        }
    }
}

internal fun BusinessTransaction.billLocation() =
    BillLocation(locationName, locationAddress, latitude, longitude)

internal fun isNearBillTime(fixAt: Long, occurredAt: Long): Boolean =
    fixAt > 0 && occurredAt > 0 && (fixAt - occurredAt) in -30_000L..30_000L

enum class BillLocationSetting(val key: String) {
    FOREGROUND("bill_location_foreground"),
    PAYMENT("bill_location_payment"),
}
