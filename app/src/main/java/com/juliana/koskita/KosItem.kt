package com.juliana.koskita

import java.io.Serializable

data class RoomTypeItem(
    val roomName: String = DEFAULT_ROOM_NAME,
    val roomPrice: Long = DEFAULT_ROOM_PRICE,
    val roomFacilities: String = DEFAULT_ROOM_FACILITIES,
    val roomImageUrl: String = ""
) : Serializable {
    companion object {
        const val DEFAULT_ROOM_NAME = "Kamar A"
        const val DEFAULT_ROOM_PRICE = 600000L
        const val DEFAULT_ROOM_FACILITIES = "Kasur, Lemari, Wi-Fi"
    }
}

data class KosItem(
    val id: String = "",
    val ownerId: String = "",
    val ownerName: String = "",
    val kosName: String = "",
    val kosType: String = DEFAULT_KOS_TYPE,
    val distanceText: String = DEFAULT_DISTANCE_TEXT,
    val rating: Double = DEFAULT_RATING,
    val reviewCount: Int = DEFAULT_REVIEW_COUNT,
    val pricePerMonth: Long = DEFAULT_PRICE_PER_MONTH,
    val roomTypeAName: String = DEFAULT_ROOM_TYPE_A_NAME,
    val roomTypeAPrice: Long = DEFAULT_ROOM_TYPE_A_PRICE,
    val roomTypeBName: String = DEFAULT_ROOM_TYPE_B_NAME,
    val roomTypeBPrice: Long = DEFAULT_ROOM_TYPE_B_PRICE,
    val roomTypes: List<RoomTypeItem> = emptyList(),
    val address: String = DEFAULT_ADDRESS,
    val facilities: String = DEFAULT_FACILITIES,
    val description: String = "",
    val imageUrl: String = "",
    val favoriteUserIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_KOS_TYPE = "Kos Putri"
        const val DEFAULT_DISTANCE_TEXT = "300 m dari Unimal"
        const val DEFAULT_RATING = 4.8
        const val DEFAULT_REVIEW_COUNT = 120
        const val DEFAULT_PRICE_PER_MONTH = 600000L
        const val DEFAULT_ROOM_TYPE_A_NAME = "Kamar A"
        const val DEFAULT_ROOM_TYPE_A_PRICE = 600000L
        const val DEFAULT_ROOM_TYPE_B_NAME = "Kamar B (AC + Balkon)"
        const val DEFAULT_ROOM_TYPE_B_PRICE = 650000L
        const val DEFAULT_ADDRESS = "Bukit Indah, Lhokseumawe"
        const val DEFAULT_FACILITIES = "Wi-Fi, Kasur, Lemari, Kamar Mandi Dalam"
    }
}