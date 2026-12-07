package com.juliana.koskita

data class KosDailyRecord(
    val id: String = "",
    val userId: String = "",
    val kosName: String = DEFAULT_KOS_NAME,
    val recordType: String = DEFAULT_RECORD_TYPE,
    val title: String = "",
    val amount: Long = 0L,
    val dueDate: String = "",
    val status: String = DEFAULT_STATUS,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_KOS_NAME = "Kos Mawar Indah"
        const val DEFAULT_RECORD_TYPE = "Laporan Fasilitas"
        const val DEFAULT_STATUS = "Menunggu"
    }
}