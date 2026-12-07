package com.juliana.koskita

import com.google.firebase.firestore.FirebaseFirestore

data class KosNotificationItem(
    val id: String = "",
    val recipientId: String = "",
    val type: String = DEFAULT_TYPE, // BOOKING_NEW, BOOKING_CANCEL, PAYMENT_DUE
    val title: String = "",
    val message: String = "",
    val kosName: String = "",
    val createdAt: Long = 0L,
    val isRead: Boolean = false
) {
    companion object {
        const val DEFAULT_TYPE = "INFO"
    }
}

object NotificationInboxStore {

    private const val COLLECTION = "kos_notifications"

    fun sendNotification(
        db: FirebaseFirestore,
        recipientId: String,
        type: String = KosNotificationItem.DEFAULT_TYPE,
        title: String,
        message: String,
        kosName: String = "",
        dedupKey: String? = null
    ) {
        if (recipientId.isBlank()) return

        val payload = hashMapOf<String, Any>(
            "recipientId" to recipientId,
            "type" to type,
            "title" to title,
            "message" to message,
            "kosName" to kosName,
            "createdAt" to System.currentTimeMillis(),
            "isRead" to false
        )

        if (!dedupKey.isNullOrBlank()) {
            val safeId = dedupKey.replace(Regex("[^A-Za-z0-9_-]"), "_")
            db.collection(COLLECTION).document(safeId).get()
                .addOnSuccessListener { doc ->
                    if (!doc.exists()) {
                        db.collection(COLLECTION).document(safeId).set(payload)
                    }
                }
        } else {
            db.collection(COLLECTION).add(payload)
        }
    }
}