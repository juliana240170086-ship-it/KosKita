package com.juliana.koskita

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatButton
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object PaymentDueNotifier {

    const val CHANNEL_ID = "koskita_payment_due_channel"

    private const val PREFS_NAME = "koskita_notif_persistence"
    private const val KEY_INBOX_JSON = "inbox_json"
    private const val KEY_SEEN_IDS_JSON = "seen_ids_json"

    private val inboxList: MutableList<KosNotificationItem> = mutableListOf()
    private val seenIds: MutableSet<String> = mutableSetOf()
    private val listeners: MutableSet<() -> Unit> = mutableSetOf()

    private var loadedFromPrefs = false
    private var initializedFirestoreOnce = false
    private var sessionStartedAt = System.currentTimeMillis()
    private var firestoreListener: ListenerRegistration? = null
    private var activeUid: String? = null

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val pattern = longArrayOf(0, 350, 150, 450, 150, 350)

            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
                enableVibration(true)
                vibrationPattern = pattern
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                setSound(
                    soundUri,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    fun playInAppNotificationSound(context: Context) {
        try {
            val appCtx = context.applicationContext
            var uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

            var ringtone = uri?.let { RingtoneManager.getRingtone(appCtx, it) }
            if (ringtone == null) {
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ringtone = uri?.let { RingtoneManager.getRingtone(appCtx, it) }
            }

            ringtone?.let { rt ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    rt.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                } else {
                    @Suppress("DEPRECATION")
                    rt.streamType = AudioManager.STREAM_NOTIFICATION
                }
                if (!rt.isPlaying) {
                    rt.play()
                }
            }
        } catch (_: Exception) {
        }
    }

    fun triggerJoltVibration(context: Context) {
        try {
            val pattern = longArrayOf(0, 350, 120, 450)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val vibrator = vm?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(pattern, -1)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun isDueNowOrPassed(dueDateMillis: Long, dueDateText: String): Boolean {
        val now = System.currentTimeMillis()
        if (dueDateMillis > 0L) {
            return now >= dueDateMillis
        }
        val cleanText = dueDateText.trim()
        if (cleanText.isEmpty()) return false

        val dateTimeFormats = listOf(
            "d MMM yyyy, HH:mm",
            "dd MMM yyyy, HH:mm",
            "d MMM yyyy HH:mm",
            "dd MMM yyyy HH:mm",
            "dd/MM/yyyy HH:mm",
            "yyyy-MM-dd HH:mm"
        )
        for (fmt in dateTimeFormats) {
            try {
                val sdf = SimpleDateFormat(fmt, Locale("id", "ID"))
                sdf.isLenient = false
                val parsed = sdf.parse(cleanText) ?: continue
                return now >= parsed.time
            } catch (_: Exception) {
            }
        }

        val dateOnlyFormats = listOf("d MMM yyyy", "dd MMM yyyy", "d MMMM yyyy", "dd/MM/yyyy", "yyyy-MM-dd")
        for (fmt in dateOnlyFormats) {
            try {
                val sdf = SimpleDateFormat(fmt, Locale("id", "ID"))
                sdf.isLenient = false
                val parsed = sdf.parse(cleanText) ?: continue
                val cal = Calendar.getInstance().apply {
                    time = parsed
                }
                return now >= cal.timeInMillis
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun notifyDuePayment(
        context: Context,
        notifId: Int,
        kosName: String,
        roomName: String,
        dueDateText: String,
        amount: Long,
        vibrateJolt: Boolean = true,
        customTitle: String? = null,
        customBody: String? = null
    ) {
        ensureChannel(context)
        if (vibrateJolt) {
            triggerJoltVibration(context)
            playInAppNotificationSound(context)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        val intent = Intent(context, PaymentReminderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(context.getString(R.string.extra_kos_name), kosName)
            putExtra(context.getString(R.string.extra_room_name), roomName)
            putExtra(context.getString(R.string.extra_due_date), dueDateText)
            putExtra(context.getString(R.string.extra_amount), amount)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pattern = longArrayOf(0, 350, 120, 450)
        val titleText = customTitle ?: context.getString(R.string.notif_due_default_title)
        val bodyText = customBody
            ?: context.getString(
                R.string.notif_due_default_body,
                kosName,
                roomName,
                rupiah.format(amount),
                dueDateText
            )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(titleText)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setColor(Color.parseColor("#8E2418"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVibrate(pattern)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        } catch (_: SecurityException) {
        }
    }

    fun ensureLoaded(context: Context) {
        if (loadedFromPrefs) return
        loadedFromPrefs = true
        sessionStartedAt = System.currentTimeMillis()

        val defaultType = context.getString(R.string.notification_default_type)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        try {
            val inboxStr = prefs.getString(KEY_INBOX_JSON, null)
            if (!inboxStr.isNullOrBlank()) {
                val arr = JSONArray(inboxStr)
                val parsed = mutableListOf<KosNotificationItem>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title", "")
                    if (title.isBlank()) continue
                    parsed.add(
                        KosNotificationItem(
                            id = o.optString("id", ""),
                            recipientId = o.optString("recipientId", ""),
                            type = o.optString("type", defaultType),
                            title = title,
                            message = o.optString("message", ""),
                            kosName = o.optString("kosName", ""),
                            createdAt = o.optLong("createdAt", 0L),
                            isRead = o.optBoolean("isRead", false)
                        )
                    )
                }
                inboxList.clear()
                inboxList.addAll(parsed.sortedByDescending { it.createdAt })
            }
        } catch (_: Exception) {
        }

        try {
            val seenStr = prefs.getString(KEY_SEEN_IDS_JSON, null)
            if (!seenStr.isNullOrBlank()) {
                val arr = JSONArray(seenStr)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) seenIds.add(s)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun saveToPrefs(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray()
        inboxList.forEach { item ->
            val o = JSONObject().apply {
                put("id", item.id)
                put("recipientId", item.recipientId)
                put("type", item.type)
                put("title", item.title)
                put("message", item.message)
                put("kosName", item.kosName)
                put("createdAt", item.createdAt)
                put("isRead", item.isRead)
            }
            arr.put(o)
        }
        prefs.edit()
            .putString(KEY_INBOX_JSON, arr.toString())
            .putString(KEY_SEEN_IDS_JSON, JSONArray(seenIds.toList()).toString())
            .apply()
    }

    fun registerListener(callback: () -> Unit) {
        listeners.add(callback)
    }

    fun unregisterListener(callback: () -> Unit) {
        listeners.remove(callback)
    }

    private fun notifyListeners() {
        listeners.toList().forEach { it.invoke() }
    }

    fun getAllItems(): List<KosNotificationItem> = inboxList.sortedByDescending { it.createdAt }

    fun getUnreadCount(): Int = inboxList.count { !it.isRead }

    fun addLocalNotification(context: Context, item: KosNotificationItem, playAlert: Boolean) {
        ensureLoaded(context)
        val exists = inboxList.any { it.id == item.id }
        if (!exists) {
            val merged = (listOf(item) + inboxList)
                .distinctBy { it.id }
                .sortedByDescending { it.createdAt }
            inboxList.clear()
            inboxList.addAll(merged)
            saveToPrefs(context)
            notifyListeners()

            if (playAlert) {
                playInAppNotificationSound(context)
                triggerJoltVibration(context)
            }
        }
    }

    fun startRealtimeForCurrentUser(context: Context) {
        ensureLoaded(context)
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid.isNullOrBlank()) return
        if (activeUid == uid && firestoreListener != null) return

        activeUid = uid
        firestoreListener?.remove()
        initializedFirestoreOnce = false

        val collectionName = context.getString(R.string.notification_firestore_collection)
        val defaultType = context.getString(R.string.notification_default_type)
        val db = FirebaseFirestore.getInstance()
        firestoreListener = db.collection(collectionName)
            .whereEqualTo("recipientId", uid)
            .addSnapshotListener { snapshots, _ ->
                val fetched = snapshots?.documents?.mapNotNull { doc ->
                    val title = doc.getString("title").orEmpty()
                    if (title.isBlank()) return@mapNotNull null
                    KosNotificationItem(
                        id = doc.id,
                        recipientId = doc.getString("recipientId").orEmpty(),
                        type = doc.getString("type").orEmpty().ifBlank { defaultType },
                        title = title,
                        message = doc.getString("message").orEmpty(),
                        kosName = doc.getString("kosName").orEmpty(),
                        createdAt = doc.getLong("createdAt") ?: 0L,
                        isRead = doc.getBoolean("isRead") ?: false
                    )
                }?.sortedByDescending { it.createdAt } ?: emptyList()

                if (!initializedFirestoreOnce) {
                    initializedFirestoreOnce = true
                    fetched.forEach { seenIds.add(it.id) }
                    saveToPrefs(context)
                    notifyListeners()
                    return@addSnapshotListener
                }

                val newlyArrived = fetched.filter {
                    !seenIds.contains(it.id) && it.createdAt >= sessionStartedAt
                }
                fetched.forEach { seenIds.add(it.id) }

                if (newlyArrived.isNotEmpty()) {
                    val merged = (newlyArrived + inboxList)
                        .distinctBy { it.id }
                        .sortedByDescending { it.createdAt }
                    inboxList.clear()
                    inboxList.addAll(merged)
                    saveToPrefs(context)
                    notifyListeners()

                    playInAppNotificationSound(context)
                    triggerJoltVibration(context)
                    Toast.makeText(
                        context,
                        context.getString(R.string.toast_new_notification, newlyArrived.first().title),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
    }

    fun markAllAsRead(context: Context) {
        ensureLoaded(context)
        val collectionName = context.getString(R.string.notification_firestore_collection)
        val db = FirebaseFirestore.getInstance()
        inboxList.filter { !it.isRead && !it.id.startsWith("due_") && it.id.isNotBlank() }.forEach { item ->
            db.collection(collectionName).document(item.id).update("isRead", true)
        }
        val updated = inboxList.map { it.copy(isRead = true) }
        inboxList.clear()
        inboxList.addAll(updated)
        saveToPrefs(context)
        notifyListeners()
    }

    fun clearAll(context: Context) {
        ensureLoaded(context)
        val collectionName = context.getString(R.string.notification_firestore_collection)
        val db = FirebaseFirestore.getInstance()
        inboxList.filter { it.id.isNotBlank() && !it.id.startsWith("due_") }.forEach { notif ->
            db.collection(collectionName).document(notif.id).delete()
        }
        inboxList.clear()
        saveToPrefs(context)
        notifyListeners()
    }

    fun showInboxSheet(context: Context) {
        ensureLoaded(context)
        markAllAsRead(context)

        val density = context.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val items = getAllItems()
        val collectionName = context.getString(R.string.notification_firestore_collection)
        val typeCancel = context.getString(R.string.notif_type_booking_cancel)
        val typeNew = context.getString(R.string.notif_type_booking_new)
        val typeDue = context.getString(R.string.notif_type_payment_due)

        val sheet = BottomSheetDialog(context)
        val mainContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding(pad, (12 * density).toInt(), pad, (24 * density).toInt())
        }

        val handle = View(context).apply {
            setBackgroundColor(Color.parseColor("#D6CBC1"))
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
        }
        mainContainer.addView(handle)

        val headerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_btn_terracotta)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        val tvTitle = TextView(context).apply {
            text = context.getString(R.string.inbox_sheet_title)
            textSize = 18f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        val tvSub = TextView(context).apply {
            text = context.getString(R.string.inbox_sheet_count, items.size)
            textSize = 12f
            setTextColor(Color.parseColor("#FDE8E4"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (3 * density).toInt() }
        }
        headerCard.addView(tvTitle)
        headerCard.addView(tvSub)
        mainContainer.addView(headerCard)

        if (items.isNotEmpty()) {
            val btnClearAll = AppCompatButton(context).apply {
                text = context.getString(R.string.btn_clear_all_notifications)
                isAllCaps = false
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_card_white)
                setTextColor(Color.parseColor("#C62828"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (38 * density).toInt()
                ).apply { bottomMargin = (10 * density).toInt() }
                setOnClickListener {
                    clearAll(context)
                    Toast.makeText(
                        context,
                        context.getString(R.string.msg_all_notifications_cleared),
                        Toast.LENGTH_SHORT
                    ).show()
                    sheet.dismiss()
                }
            }
            mainContainer.addView(btnClearAll)
        }

        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * density).toInt()
            )
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        if (items.isEmpty()) {
            val emptyBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_card_white)
                setPadding(pad, (24 * density).toInt(), pad, (24 * density).toInt())
            }
            val tvEmpty = TextView(context).apply {
                text = context.getString(R.string.inbox_empty_title)
                textSize = 15f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(Color.parseColor("#241B18"))
            }
            val tvEmptySub = TextView(context).apply {
                text = context.getString(R.string.inbox_empty_desc)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }
            emptyBox.addView(tvEmpty)
            emptyBox.addView(tvEmptySub)
            listContainer.addView(emptyBox)
        } else {
            val timeFmt = SimpleDateFormat("dd MMM, HH:mm", Locale("id", "ID"))
            items.forEach { notif ->
                val titleColor = when (notif.type) {
                    typeCancel -> Color.parseColor("#C62828")
                    typeNew -> Color.parseColor("#1565C0")
                    typeDue -> Color.parseColor("#8E2418")
                    else -> Color.parseColor("#241B18")
                }
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card_white)
                    setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * density).toInt() }
                    setOnClickListener {
                        sheet.dismiss()
                        context.startActivity(Intent(context, PaymentReminderActivity::class.java))
                    }
                }
                val tvItemTitle = TextView(context).apply {
                    text = notif.title
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(titleColor)
                }
                val tvItemMsg = TextView(context).apply {
                    text = notif.message
                    textSize = 12f
                    setTextColor(Color.parseColor("#241B18"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                }
                val bottomRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6 * density).toInt() }
                }
                val tvItemTime = TextView(context).apply {
                    text = if (notif.createdAt > 0L) {
                        timeFmt.format(Date(notif.createdAt))
                    } else {
                        context.getString(R.string.time_just_now)
                    }
                    textSize = 11f
                    setTextColor(Color.parseColor("#5E524E"))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnDeleteItem = TextView(context).apply {
                    text = context.getString(R.string.btn_delete_item)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.parseColor("#C62828"))
                    setOnClickListener {
                        if (notif.id.isNotBlank() && !notif.id.startsWith("due_")) {
                            FirebaseFirestore.getInstance().collection(collectionName).document(notif.id).delete()
                        }
                        inboxList.removeAll { it.id == notif.id }
                        saveToPrefs(context)
                        notifyListeners()
                        Toast.makeText(
                            context,
                            context.getString(R.string.msg_notification_deleted),
                            Toast.LENGTH_SHORT
                        ).show()
                        sheet.dismiss()
                        showInboxSheet(context)
                    }
                }
                bottomRow.addView(tvItemTime)
                bottomRow.addView(btnDeleteItem)

                card.addView(tvItemTitle)
                card.addView(tvItemMsg)
                card.addView(bottomRow)
                listContainer.addView(card)
            }
        }

        scrollView.addView(listContainer)
        mainContainer.addView(scrollView)

        val btnOpenReminder = AppCompatButton(context).apply {
            text = context.getString(R.string.btn_open_payment_reminder)
            isAllCaps = false
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_btn_terracotta)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            ).apply { topMargin = (10 * density).toInt() }
            setOnClickListener {
                sheet.dismiss()
                context.startActivity(Intent(context, PaymentReminderActivity::class.java))
            }
        }
        mainContainer.addView(btnOpenReminder)

        sheet.setContentView(mainContainer)
        sheet.show()
    }
}