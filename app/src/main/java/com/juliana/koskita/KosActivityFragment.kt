package com.juliana.koskita

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.juliana.koskita.databinding.FragmentKosActivityBinding
import com.juliana.koskita.databinding.ItemDailyRecordBinding
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class KosActivityFragment : Fragment() {

    companion object {
        private const val PREFS_NAME = "koskita_notif_persistence"
        private const val KEY_SCHEDULES_JSON = "schedules_json"
        private const val KEY_INBOX_JSON = "inbox_json"
        private const val KEY_ALERTED_JSON = "alerted_json"
        private const val KEY_DISMISSED_JSON = "dismissed_json"
        private const val KEY_SEEN_IDS_JSON = "seen_ids_json"

        private var persistedCustomSchedules: MutableMap<String, Pair<String, Long>> = mutableMapOf()
        private var persistedInboxList: MutableList<KosNotificationItem> = mutableListOf()
        private var persistedSeenIds: MutableSet<String> = mutableSetOf()
        private var persistedAlertedKeys: MutableSet<String> = mutableSetOf()
        private var persistedDismissedKeys: MutableSet<String> = mutableSetOf()
        private var isLoadedFromDisk: Boolean = false
        private var hasInitializedInboxOnce: Boolean = false
        private var sessionStartedAt: Long = System.currentTimeMillis()
    }

    private var _binding: FragmentKosActivityBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private var recordsListener: ListenerRegistration? = null
    private var incomingBookingsListener: ListenerRegistration? = null
    private var ownerKosListener: ListenerRegistration? = null
    private var roomSchedulesListener: ListenerRegistration? = null
    private var notificationsListener: ListenerRegistration? = null

    private var kosNamesList: MutableList<String> = mutableListOf()
    private var kosMetaByName: MutableMap<String, Triple<String, String, String>> = mutableMapOf()
    private var myKosIds: Set<String> = emptySet()
    private var myKosNames: Set<String> = emptySet()

    private var bookerInfoByRecordId: Map<String, Pair<String, String>> = emptyMap()
    private var ownerIdByRecordId: Map<String, String> = emptyMap()
    private var userIdByRecordId: Map<String, String> = emptyMap()
    private var roomSchedulesByKey: Map<String, Pair<String, Long>> = emptyMap()

    private var allRecords: List<KosDailyRecord> = emptyList()
    private var incomingBookingsForMyKos: List<KosDailyRecord> = emptyList()
    private var activeCategoryFilter: Int = 0

    // State UI (Loading & Error)
    private var isRecordsLoading: Boolean = true
    private var recordsErrorTitle: String? = null
    private var recordsErrorMessage: String? = null
    private var loadingStateBox: LinearLayout? = null
    private var errorStateBox: LinearLayout? = null
    private var tvErrorStateTitle: TextView? = null
    private var tvErrorStateDetail: TextView? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRecordsRequestCompleted: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentKosActivityBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        if (kosNamesList.isEmpty()) {
            kosNamesList.add(getString(R.string.activity_default_kos_name))
        }

        loadStateFromPrefsIfNeeded(requireContext())

        binding.rvDailyRecords.layoutManager = LinearLayoutManager(requireContext())

        setupStateViews()
        injectQuickPaymentReminderButton()
        startAllDataListeners()

        binding.btnFilterCatAll.setOnClickListener { applyCategoryFilter(0) }
        binding.btnFilterCatBooking.setOnClickListener { applyCategoryFilter(1) }
        binding.btnFilterCatFacility.setOnClickListener { applyCategoryFilter(2) }
        binding.btnFilterCatExpense.setOnClickListener { applyCategoryFilter(3) }

        binding.btnAddDailyRecord.setOnClickListener {
            showAddRecordBottomSheet()
        }

        binding.cardBookingSummary.setOnClickListener {
            showIncomingBookingsDetailSheet()
        }
    }

    private fun isNetworkConnected(): Boolean {
        val ctx = context ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            info != null && info.isConnected
        }
    }

    private fun startNetworkTimeout(onTimeout: () -> Unit) {
        cancelNetworkTimeout()
        isRecordsRequestCompleted = false
        val runnable = Runnable {
            if (!isRecordsRequestCompleted && isAdded && _binding != null) {
                isRecordsRequestCompleted = true
                onTimeout()
            }
        }
        activeTimeoutRunnable = runnable
        timeoutHandler.postDelayed(runnable, 6000L)
    }

    private fun cancelNetworkTimeout() {
        isRecordsRequestCompleted = true
        activeTimeoutRunnable?.let { timeoutHandler.removeCallbacks(it) }
        activeTimeoutRunnable = null
    }

    private fun startAllDataListeners() {
        cancelNetworkTimeout()
        recordsListener?.remove()
        incomingBookingsListener?.remove()
        ownerKosListener?.remove()
        roomSchedulesListener?.remove()
        notificationsListener?.remove()

        if (!isNetworkConnected() && allRecords.isEmpty()) {
            isRecordsLoading = false
            recordsErrorTitle = getString(R.string.err_network_title)
            recordsErrorMessage = getString(R.string.err_network_offline_detail)
            refreshSummaryAndList()
            context?.let {
                Toast.makeText(it, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
            }
            return
        }

        isRecordsLoading = true
        recordsErrorTitle = null
        recordsErrorMessage = null
        refreshSummaryAndList()

        if (allRecords.isEmpty()) {
            startNetworkTimeout {
                recordsListener?.remove()
                if (allRecords.isEmpty()) {
                    isRecordsLoading = false
                    recordsErrorTitle = getString(R.string.err_network_title)
                    recordsErrorMessage = getString(R.string.err_network_timeout_detail)
                    refreshSummaryAndList()
                    context?.let {
                        Toast.makeText(it, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    isRecordsLoading = false
                    refreshSummaryAndList()
                }
            }
        }

        loadAvailableKosNames()
        setupOwnerKosListener()
        setupRoomSchedulesListener()
        setupRecordsList()
        setupIncomingBookingsListener()
        setupNotificationsInboxListener()
    }

    private fun setupStateViews() {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        val parentGroup = currentBinding.rvDailyRecords.parent as? ViewGroup ?: return
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)
        val insertIdx = parentGroup.indexOfChild(currentBinding.rvDailyRecords).coerceAtLeast(0)

        if (parentGroup.findViewWithTag<View>("kos_activity_loading_box") == null) {
            val lBox = LinearLayout(ctx).apply {
                tag = "kos_activity_loading_box"
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = (20 * density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                }
            }

            val pb = ProgressBar(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (34 * density).toInt(),
                    (34 * density).toInt()
                )
            }

            val tvLoad = TextView(ctx).apply {
                text = getString(R.string.loading_daily_records)
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt() }
            }

            lBox.addView(pb)
            lBox.addView(tvLoad)
            parentGroup.addView(lBox, insertIdx)
            loadingStateBox = lBox
        }

        if (parentGroup.findViewWithTag<View>("kos_activity_error_box") == null) {
            val eBox = LinearLayout(ctx).apply {
                tag = "kos_activity_error_box"
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14 * density
                    setColor(if (isNight) Color.parseColor("#2B1C1B") else Color.parseColor("#FDECEC"))
                    setStroke((1 * density).toInt(), Color.parseColor("#E5A9A9"))
                }
                val pad = (16 * density).toInt()
                setPadding(pad, pad, pad, pad)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                }
            }

            val tvErrTitle = TextView(ctx).apply {
                text = getString(R.string.err_network_title)
                textSize = 14f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.parseColor("#C62828"))
                gravity = Gravity.CENTER
            }

            val tvErrDesc = TextView(ctx).apply {
                text = getString(R.string.err_network_offline_detail)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val btnRetry = AppCompatButton(ctx).apply {
                text = getString(R.string.btn_retry)
                isAllCaps = false
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.bg_btn_terracotta)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (38 * density).toInt()
                ).apply {
                    topMargin = (10 * density).toInt()
                    val hPad = (20 * density).toInt()
                    setPadding(hPad, 0, hPad, 0)
                }
                setOnClickListener {
                    startAllDataListeners()
                }
            }

            eBox.addView(tvErrTitle)
            eBox.addView(tvErrDesc)
            eBox.addView(btnRetry)
            parentGroup.addView(eBox, insertIdx + 1)
            errorStateBox = eBox
            tvErrorStateTitle = tvErrTitle
            tvErrorStateDetail = tvErrDesc
        }
    }

    private fun loadStateFromPrefsIfNeeded(ctx: Context) {
        if (isLoadedFromDisk) return
        isLoadedFromDisk = true
        sessionStartedAt = System.currentTimeMillis()

        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        try {
            val schedStr = prefs.getString(KEY_SCHEDULES_JSON, null)
            if (!schedStr.isNullOrBlank()) {
                val obj = JSONObject(schedStr)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val itemObj = obj.optJSONObject(k) ?: continue
                    val label = itemObj.optString("label", "")
                    val millis = itemObj.optLong("millis", 0L)
                    if (k.isNotBlank() && millis > 0L) {
                        persistedCustomSchedules[k] = Pair(label, millis)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val inboxStr = prefs.getString(KEY_INBOX_JSON, null)
            if (!inboxStr.isNullOrBlank()) {
                val arr = JSONArray(inboxStr)
                val loaded = mutableListOf<KosNotificationItem>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title", "")
                    if (title.isBlank()) continue
                    loaded.add(
                        KosNotificationItem(
                            id = o.optString("id", ""),
                            recipientId = o.optString("recipientId", ""),
                            type = o.optString("type", "PAYMENT_DUE"),
                            title = title,
                            message = o.optString("message", ""),
                            kosName = o.optString("kosName", ""),
                            createdAt = o.optLong("createdAt", 0L),
                            isRead = o.optBoolean("isRead", false)
                        )
                    )
                }
                persistedInboxList.clear()
                persistedInboxList.addAll(loaded.sortedByDescending { it.createdAt })
            }
        } catch (_: Exception) {
        }

        try {
            val alertedStr = prefs.getString(KEY_ALERTED_JSON, null)
            if (!alertedStr.isNullOrBlank()) {
                val arr = JSONArray(alertedStr)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) persistedAlertedKeys.add(s)
                }
            }
        } catch (_: Exception) {
        }

        try {
            val dismissedStr = prefs.getString(KEY_DISMISSED_JSON, null)
            if (!dismissedStr.isNullOrBlank()) {
                val arr = JSONArray(dismissedStr)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) persistedDismissedKeys.add(s)
                }
            }
        } catch (_: Exception) {
        }

        try {
            val seenStr = prefs.getString(KEY_SEEN_IDS_JSON, null)
            if (!seenStr.isNullOrBlank()) {
                val arr = JSONArray(seenStr)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) persistedSeenIds.add(s)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveStateToPrefs() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val schedObj = JSONObject()
        persistedCustomSchedules.forEach { (k, pair) ->
            val itemObj = JSONObject().apply {
                put("label", pair.first)
                put("millis", pair.second)
            }
            schedObj.put(k, itemObj)
        }

        val inboxArr = JSONArray()
        persistedInboxList.forEach { item ->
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
            inboxArr.put(o)
        }

        prefs.edit()
            .putString(KEY_SCHEDULES_JSON, schedObj.toString())
            .putString(KEY_INBOX_JSON, inboxArr.toString())
            .putString(KEY_ALERTED_JSON, JSONArray(persistedAlertedKeys.toList()).toString())
            .putString(KEY_DISMISSED_JSON, JSONArray(persistedDismissedKeys.toList()).toString())
            .putString(KEY_SEEN_IDS_JSON, JSONArray(persistedSeenIds.toList()).toString())
            .apply()
    }

    private fun isReminderOnlyType(recordType: String): Boolean {
        val clean = recordType.trim()
        if (clean.contains("Booking", ignoreCase = true)) return false
        return clean.contains("Pengingat", ignoreCase = true) ||
                clean.equals("Tagihan", ignoreCase = true) ||
                clean.startsWith("Pengingat Tagihan", ignoreCase = true)
    }

    private fun isCurrentUserOwnerOfRecord(item: KosDailyRecord): Boolean {
        val uid = auth.currentUser?.uid ?: return false
        val cleanKos = item.kosName.trim()
        val recordOwnerId = ownerIdByRecordId[item.id].orEmpty()
        val listingOwnerId = kosMetaByName[cleanKos]?.third.orEmpty()

        return (recordOwnerId.isNotEmpty() && recordOwnerId == uid) ||
                (listingOwnerId.isNotEmpty() && listingOwnerId == uid) ||
                myKosNames.contains(cleanKos)
    }

    private fun normalizeRoomKey(kosName: String, roomName: String): String {
        val cleanKos = kosName.trim().lowercase(Locale("id", "ID"))
        val beforeBullet = roomName.substringBefore("•").substringBefore("(").trim()
        val roomMatch = Regex("""kamar\s+[a-z0-9]+""", RegexOption.IGNORE_CASE).find(beforeBullet)?.value
        val defaultRoom = if (isAdded) {
            getString(R.string.activity_default_room_name).lowercase(Locale("id", "ID"))
        } else {
            "kamar a"
        }
        val cleanRoom = (roomMatch ?: beforeBullet.ifBlank { roomName.trim() })
            .lowercase(Locale("id", "ID"))
            .ifBlank { defaultRoom }
        return "$cleanKos|$cleanRoom"
    }

    private fun findCustomScheduleForRecord(rec: KosDailyRecord): Pair<String, Long>? {
        val shortKey = normalizeRoomKey(rec.kosName, rec.title)
        persistedCustomSchedules[shortKey]?.let { return it }

        val targetKos = rec.kosName.trim().lowercase(Locale("id", "ID"))
        val roomPart = shortKey.substringAfter("|", "")
        if (targetKos.isNotEmpty() && roomPart.isNotEmpty()) {
            persistedCustomSchedules.entries.firstOrNull { (key, _) ->
                val parts = key.split("|", limit = 2)
                parts.size == 2 && parts[0].trim() == targetKos && parts[1].contains(roomPart)
            }?.value?.let { return it }
        }

        val exactKey = "${rec.kosName.trim().lowercase(Locale("id", "ID"))}|${rec.title.trim().lowercase(Locale("id", "ID"))}"
        roomSchedulesByKey[exactKey]?.let { if (it.second > 0L) return it }
        roomSchedulesByKey[shortKey]?.let { if (it.second > 0L) return it }

        val parsedFromRecord = parseDueMillisFromText(rec.dueDate)
        if (parsedFromRecord > 0L) {
            return Pair(rec.dueDate.trim(), parsedFromRecord)
        }
        return null
    }

    private fun findDisplayScheduleForRecord(rec: KosDailyRecord): Pair<String, Long>? {
        findCustomScheduleForRecord(rec)?.let { return it }

        val exactKey = "${rec.kosName.trim().lowercase(Locale("id", "ID"))}|${rec.title.trim().lowercase(Locale("id", "ID"))}"
        roomSchedulesByKey[exactKey]?.let { return it }

        val shortKey = normalizeRoomKey(rec.kosName, rec.title)
        roomSchedulesByKey[shortKey]?.let { return it }

        val targetKos = rec.kosName.trim().lowercase(Locale("id", "ID"))
        val roomPart = shortKey.substringAfter("|", "")
        if (targetKos.isNotEmpty() && roomPart.isNotEmpty()) {
            return roomSchedulesByKey.entries.firstOrNull { (key, _) ->
                val parts = key.split("|", limit = 2)
                parts.size == 2 && parts[0].trim() == targetKos && parts[1].contains(roomPart)
            }?.value
        }
        return null
    }

    private fun formatRoomDisplay(roomName: String): String {
        val trimmed = roomName.trim()
        if (trimmed.isEmpty()) {
            return if (isAdded) getString(R.string.activity_default_room_name) else "Kamar A"
        }
        return trimmed.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
        }
    }

    private fun formatRegisterDate(createdAt: Long): String {
        if (createdAt <= 0L) return "-"
        return SimpleDateFormat("d MMM yyyy", Locale("id", "ID")).format(Date(createdAt))
    }

    private fun parseDueMillisFromText(dueDateText: String): Long {
        val clean = dueDateText.trim()
        if (clean.isEmpty()) return 0L

        val patterns = listOf(
            "d MMM yyyy, HH:mm",
            "dd MMM yyyy, HH:mm",
            "d MMMM yyyy, HH:mm",
            "dd MMMM yyyy, HH:mm",
            "d MMM yyyy HH:mm",
            "dd MMM yyyy HH:mm",
            "yyyy-MM-dd HH:mm",
            "dd/MM/yyyy HH:mm"
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale("id", "ID"))
                sdf.isLenient = false
                val parsed = sdf.parse(clean)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun formatPaymentScheduleDisplay(
        dueDateText: String,
        dueDateMillis: Long,
        fallbackCreatedAt: Long
    ): String {
        val cleanText = dueDateText.trim()
        val dateTimeFmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale("id", "ID"))
        val dateOnlyFmt = SimpleDateFormat("d MMM yyyy", Locale("id", "ID"))
        val timeOnlyFmt = SimpleDateFormat("HH:mm", Locale("id", "ID"))

        if (cleanText.contains(":")) {
            return cleanText
        }

        if (dueDateMillis > 0L) {
            val formattedDt = dateTimeFmt.format(Date(dueDateMillis))
            return if (cleanText.isNotBlank()) {
                "$cleanText, ${timeOnlyFmt.format(Date(dueDateMillis))}"
            } else {
                formattedDt
            }
        }

        if (cleanText.isNotBlank()) {
            return "$cleanText, 08:00"
        }

        return if (fallbackCreatedAt > 0L) {
            "${dateOnlyFmt.format(Date(fallbackCreatedAt))}, 08:00"
        } else {
            "-"
        }
    }

    private fun checkIsOwnerOfKos(
        uid: String?,
        kosId: String,
        kosName: String,
        callback: (isOwner: Boolean, resolvedOwnerId: String, resolvedKosId: String) -> Unit
    ) {
        if (uid.isNullOrBlank()) {
            callback(false, "", kosId)
            return
        }

        if (kosId.isNotBlank()) {
            db.collection("kos_listings").document(kosId).get()
                .addOnSuccessListener { doc ->
                    val ownerId = doc.getString("ownerId").orEmpty()
                    callback(ownerId.isNotEmpty() && ownerId == uid, ownerId, doc.id)
                }
                .addOnFailureListener {
                    checkOwnerByKosName(uid, kosName, callback)
                }
        } else {
            checkOwnerByKosName(uid, kosName, callback)
        }
    }

    private fun checkOwnerByKosName(
        uid: String,
        kosName: String,
        callback: (isOwner: Boolean, resolvedOwnerId: String, resolvedKosId: String) -> Unit
    ) {
        val cleanName = kosName.trim()
        if (cleanName.isEmpty()) {
            callback(false, "", "")
            return
        }

        db.collection("kos_listings")
            .whereEqualTo("kosName", cleanName)
            .limit(1)
            .get()
            .addOnSuccessListener { snap ->
                val doc = snap.documents.firstOrNull()
                val ownerId = doc?.getString("ownerId").orEmpty()
                callback(ownerId.isNotEmpty() && ownerId == uid, ownerId, doc?.id.orEmpty())
            }
            .addOnFailureListener {
                callback(false, "", "")
            }
    }

    private fun openRoomScheduleDialog(item: KosDailyRecord) {
        val ctx = context ?: return
        if (!isNetworkConnected()) {
            Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
            return
        }
        val defaultAmount = getString(R.string.activity_default_amount).toLongOrNull() ?: 600_000L
        val resolvedKosName = item.kosName.trim().ifBlank { getString(R.string.activity_default_kos_name) }
        val meta = kosMetaByName[resolvedKosName]
        val roomKey = normalizeRoomKey(resolvedKosName, item.title)
        val currentMillis = findDisplayScheduleForRecord(item)?.second ?: parseDueMillisFromText(item.dueDate)
        val uid = auth.currentUser?.uid

        checkIsOwnerOfKos(uid, meta?.first.orEmpty(), resolvedKosName) { isOwner, resolvedOwnerId, resolvedKosId ->
            if (!isOwner) {
                Toast.makeText(
                    ctx,
                    getString(R.string.err_detail_not_owner_edit),
                    Toast.LENGTH_LONG
                ).show()
                return@checkIsOwnerOfKos
            }

            val cal = Calendar.getInstance().apply {
                timeInMillis = if (currentMillis > 0L) currentMillis else System.currentTimeMillis()
            }

            DatePickerDialog(
                ctx,
                { _, year, month, dayOfMonth ->
                    val chosenCal = Calendar.getInstance().apply {
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month)
                        set(Calendar.DAY_OF_MONTH, dayOfMonth)
                    }

                    TimePickerDialog(
                        ctx,
                        { _, hourOfDay, minute ->
                            chosenCal.set(Calendar.HOUR_OF_DAY, hourOfDay)
                            chosenCal.set(Calendar.MINUTE, minute)
                            chosenCal.set(Calendar.SECOND, 0)
                            chosenCal.set(Calendar.MILLISECOND, 0)

                            val chosenMillis = chosenCal.timeInMillis
                            val scheduleLabel = SimpleDateFormat("d MMM yyyy, HH:mm", Locale("id", "ID"))
                                .format(Date(chosenMillis))
                            val targetAmount = if (item.amount > 0L) item.amount else defaultAmount

                            persistedAlertedKeys.removeAll { it.startsWith("${item.id}_") }
                            persistedDismissedKeys.removeAll { it.startsWith("${item.id}_") }
                            persistedCustomSchedules[roomKey] = Pair(scheduleLabel, chosenMillis)
                            roomSchedulesByKey = roomSchedulesByKey + (roomKey to Pair(scheduleLabel, chosenMillis))
                            saveStateToPrefs()

                            syncScheduleAcrossRoomAndBookings(
                                ctx = ctx,
                                kosId = resolvedKosId.ifBlank { meta?.first.orEmpty() },
                                kosName = resolvedKosName,
                                roomName = item.title,
                                ownerId = resolvedOwnerId.ifBlank { uid.orEmpty() },
                                amount = targetAmount,
                                dueDateMillis = chosenMillis,
                                dueDateLabel = scheduleLabel
                            ) {
                                refreshSummaryAndList()
                            }
                        },
                        cal.get(Calendar.HOUR_OF_DAY),
                        cal.get(Calendar.MINUTE),
                        true
                    ).show()
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
    }

    private fun syncScheduleAcrossRoomAndBookings(
        ctx: Context,
        kosId: String,
        kosName: String,
        roomName: String,
        ownerId: String,
        amount: Long,
        dueDateMillis: Long,
        dueDateLabel: String,
        onDone: () -> Unit = {}
    ) {
        val roomKey = normalizeRoomKey(kosName, roomName)
        val formattedRoom = formatRoomDisplay(roomKey.substringAfter("|", roomName))

        val scheduleData = hashMapOf<String, Any>(
            "roomKey" to roomKey,
            "kosId" to kosId,
            "kosName" to kosName.trim(),
            "roomName" to formattedRoom,
            "ownerId" to ownerId,
            "amount" to amount,
            "dueDate" to dueDateLabel,
            "dueDateMillis" to dueDateMillis,
            "updatedAt" to System.currentTimeMillis()
        )

        db.collection("kos_room_schedules").document(roomKey).set(scheduleData)

        db.collection("kos_daily_records")
            .whereEqualTo("kosName", kosName.trim())
            .get()
            .addOnSuccessListener { snap ->
                for (doc in snap.documents) {
                    val docTitle = doc.getString("title").orEmpty()
                    val docType = doc.getString("recordType").orEmpty()
                    val isRoomMatching = normalizeRoomKey(kosName, docTitle) == roomKey
                    val isBookingOrBill = docType.contains("Booking", ignoreCase = true) ||
                            docType.contains("Tagihan", ignoreCase = true)

                    if (isRoomMatching && isBookingOrBill) {
                        val updateMap = mutableMapOf<String, Any>(
                            "dueDate" to dueDateLabel,
                            "dueDateMillis" to dueDateMillis,
                            "roomKey" to roomKey,
                            "ownerId" to ownerId
                        )
                        if (amount > 0L) {
                            updateMap["amount"] = amount
                        }
                        doc.reference.update(updateMap)
                    }
                }
                Toast.makeText(
                    ctx,
                    getString(R.string.msg_record_updated),
                    Toast.LENGTH_SHORT
                ).show()
                onDone()
            }
            .addOnFailureListener {
                Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                onDone()
            }
    }

    private fun setupRoomSchedulesListener() {
        roomSchedulesListener = db.collection("kos_room_schedules")
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val updatedMap = mutableMapOf<String, Pair<String, Long>>()
                for (doc in snapshots?.documents.orEmpty()) {
                    val key = doc.getString("roomKey")?.trim()?.lowercase(Locale("id", "ID"))
                        ?: normalizeRoomKey(
                            doc.getString("kosName").orEmpty(),
                            doc.getString("roomName").orEmpty()
                        )
                    val label = doc.getString("dueDate").orEmpty()
                    val millis = doc.getLong("dueDateMillis") ?: 0L
                    if (key.isNotBlank()) {
                        updatedMap[key] = Pair(label, millis)
                        if (millis > 0L && persistedCustomSchedules.containsKey(key)) {
                            persistedCustomSchedules[key] = Pair(label, millis)
                        }
                    }
                }
                roomSchedulesByKey = updatedMap
                saveStateToPrefs()
                refreshSummaryAndList()
            }
    }

    private fun setupNotificationsInboxListener() {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            refreshNotificationInboxSlot()
            return
        }

        if (!hasInitializedInboxOnce) {
            sessionStartedAt = System.currentTimeMillis()
        }
        refreshNotificationInboxSlot()

        notificationsListener = db.collection("kos_notifications")
            .whereEqualTo("recipientId", uid)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val ctx = context ?: return@addSnapshotListener

                val allFetched = snapshots?.documents?.mapNotNull { doc ->
                    val title = doc.getString("title").orEmpty()
                    if (title.isBlank()) return@mapNotNull null
                    KosNotificationItem(
                        id = doc.id,
                        recipientId = doc.getString("recipientId").orEmpty(),
                        type = doc.getString("type").orEmpty().ifBlank { "INFO" },
                        title = title,
                        message = doc.getString("message").orEmpty(),
                        kosName = doc.getString("kosName").orEmpty(),
                        createdAt = doc.getLong("createdAt") ?: 0L,
                        isRead = doc.getBoolean("isRead") ?: false
                    )
                }?.sortedByDescending { it.createdAt } ?: emptyList()

                if (!hasInitializedInboxOnce) {
                    hasInitializedInboxOnce = true
                    allFetched.forEach { persistedSeenIds.add(it.id) }
                    saveStateToPrefs()
                    refreshNotificationInboxSlot()
                    return@addSnapshotListener
                }

                val newlyArrived = allFetched.filter {
                    !persistedSeenIds.contains(it.id) && it.createdAt >= sessionStartedAt
                }
                allFetched.forEach { persistedSeenIds.add(it.id) }

                if (newlyArrived.isNotEmpty()) {
                    val merged = (newlyArrived + persistedInboxList)
                        .distinctBy { it.id }
                        .sortedByDescending { it.createdAt }
                    persistedInboxList.clear()
                    persistedInboxList.addAll(merged)
                    saveStateToPrefs()

                    PaymentDueNotifier.playInAppNotificationSound(ctx)
                    PaymentDueNotifier.triggerJoltVibration(ctx)
                    val latest = newlyArrived.first()
                    Toast.makeText(
                        ctx,
                        latest.title,
                        Toast.LENGTH_SHORT
                    ).show()
                }

                refreshNotificationInboxSlot()
            }
    }

    private fun getDueUnpaidRecords(): List<KosDailyRecord> {
        val now = System.currentTimeMillis()
        val paidStatus = if (isAdded) getString(R.string.record_status_paid) else "Selesai / Lunas"
        return allRecords.filter { rec ->
            val customSchedule = findCustomScheduleForRecord(rec) ?: return@filter false
            val targetMillis = if (customSchedule.second > 0L) {
                customSchedule.second
            } else {
                parseDueMillisFromText(customSchedule.first)
            }
            if (targetMillis <= 0L || now < targetMillis) return@filter false

            val isBookingOrBill = rec.recordType.contains("Booking", ignoreCase = true) ||
                    rec.recordType.contains("Tagihan", ignoreCase = true)
            val isUnpaid = !rec.status.equals(paidStatus, ignoreCase = true)
            isBookingOrBill && isUnpaid
        }
    }

    private fun getActiveDueRecordsForInbox(): List<KosDailyRecord> {
        return getDueUnpaidRecords().filter { rec ->
            val customSchedule = findCustomScheduleForRecord(rec)
            val dueDateLabel = formatPaymentScheduleDisplay(
                dueDateText = customSchedule?.first.orEmpty(),
                dueDateMillis = customSchedule?.second ?: 0L,
                fallbackCreatedAt = rec.createdAt
            )
            !persistedDismissedKeys.contains("${rec.id}_$dueDateLabel")
        }
    }

    private fun checkAndTriggerDueNotifications() {
        val ctx = context ?: return
        val uid = auth.currentUser?.uid ?: return
        val defaultAmount = getString(R.string.activity_default_amount).toLongOrNull() ?: 600_000L
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        val dueList = getDueUnpaidRecords()
        var addedNewDue = false

        dueList.forEach { rec ->
            val customSchedule = findCustomScheduleForRecord(rec) ?: return@forEach
            val effectiveDueDate = formatPaymentScheduleDisplay(
                dueDateText = customSchedule.first,
                dueDateMillis = customSchedule.second,
                fallbackCreatedAt = rec.createdAt
            )
            val alertKey = "${rec.id}_$effectiveDueDate"
            val itemId = "due_${rec.id}_${effectiveDueDate.hashCode()}"
            val alreadyInInbox = persistedInboxList.any { it.id == itemId }

            if (!persistedDismissedKeys.contains(alertKey)) {
                val isFirstAlert = !persistedAlertedKeys.contains(alertKey)
                if (isFirstAlert) {
                    persistedAlertedKeys.add(alertKey)
                    addedNewDue = true
                }

                if (!alreadyInInbox) {
                    val nominal = if (rec.amount > 0L) rec.amount else defaultAmount
                    val roomDisplay = formatRoomDisplay(
                        normalizeRoomKey(rec.kosName, rec.title).substringAfter("|", rec.title)
                    )
                    val item = KosNotificationItem(
                        id = itemId,
                        recipientId = uid,
                        type = "PAYMENT_DUE",
                        title = "${rec.kosName} • $roomDisplay",
                        message = "$roomDisplay (${rupiah.format(nominal)}) • $effectiveDueDate",
                        kosName = rec.kosName,
                        createdAt = System.currentTimeMillis(),
                        isRead = !isFirstAlert
                    )

                    val merged = (listOf(item) + persistedInboxList)
                        .distinctBy { it.id }
                        .sortedByDescending { it.createdAt }
                    persistedInboxList.clear()
                    persistedInboxList.addAll(merged)
                }
            }
        }

        saveStateToPrefs()

        if (addedNewDue) {
            PaymentDueNotifier.playInAppNotificationSound(ctx)
            PaymentDueNotifier.triggerJoltVibration(ctx)
        }
    }

    private fun injectQuickPaymentReminderButton() {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        val parentGroup = currentBinding.btnAddDailyRecord.parent as? ViewGroup ?: return
        if (parentGroup.findViewWithTag<View>("btn_quick_payment_reminder") != null) return

        val density = ctx.resources.displayMetrics.density
        val insertIndex = (parentGroup.indexOfChild(currentBinding.btnAddDailyRecord) + 1)
            .coerceAtMost(parentGroup.childCount)

        val btnReminder = AppCompatButton(ctx).apply {
            tag = "btn_quick_payment_reminder"
            text = getString(R.string.btn_view_payment_reminder)
            isAllCaps = false
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_card_white)
            setTextColor(Color.parseColor("#8E2418"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
            setOnClickListener {
                startActivity(Intent(ctx, PaymentReminderActivity::class.java))
            }
        }

        parentGroup.addView(btnReminder, insertIndex)
        refreshNotificationInboxSlot()
    }

    private fun refreshNotificationInboxSlot() {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        val parentGroup = currentBinding.btnAddDailyRecord.parent as? ViewGroup ?: return
        val density = ctx.resources.displayMetrics.density

        var slot = parentGroup.findViewWithTag<LinearLayout>("notif_inbox_slot")
        if (slot == null) {
            val anchor = parentGroup.findViewWithTag<View>("btn_quick_payment_reminder")
                ?: currentBinding.btnAddDailyRecord
            val insertIndex = (parentGroup.indexOfChild(anchor) + 1)
                .coerceAtMost(parentGroup.childCount)

            slot = LinearLayout(ctx).apply {
                tag = "notif_inbox_slot"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card_white)
                val padH = (12 * density).toInt()
                val padV = (9 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
            }

            val iconBox = LinearLayout(ctx).apply {
                tag = "notif_icon_box"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#FDE8E4"))
                val s = (38 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
            }

            val tvIcon = TextView(ctx).apply {
                text = getString(R.string.activity_bell_emoji)
                textSize = 16f
                gravity = Gravity.CENTER
            }
            iconBox.addView(tvIcon)

            val tvLabel = TextView(ctx).apply {
                tag = "tv_notif_inbox_label"
                text = getString(R.string.label_notif_inbox, 0)
                textSize = 12.5f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.parseColor("#241B18"))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = (10 * density).toInt()
                }
            }

            val tvBadge = TextView(ctx).apply {
                tag = "tv_notif_inbox_badge"
                text = "0"
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setBackgroundColor(Color.parseColor("#FDE8E4"))
                setTextColor(Color.parseColor("#8E2418"))
                setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            }

            slot.addView(iconBox)
            slot.addView(tvLabel)
            slot.addView(tvBadge)
            parentGroup.addView(slot, insertIndex)
        }

        val dueCount = getActiveDueRecordsForInbox().size
        val displayCount = maxOf(persistedInboxList.size, dueCount)
        val unreadCount = persistedInboxList.count { !it.isRead }
        val tvLabel = slot.findViewWithTag<TextView>("tv_notif_inbox_label")
        val tvBadge = slot.findViewWithTag<TextView>("tv_notif_inbox_badge")
        val iconBox = slot.findViewWithTag<LinearLayout>("notif_icon_box")

        val totalAlert = unreadCount + dueCount
        if (totalAlert > 0) {
            tvLabel?.text = getString(R.string.label_notif_inbox, displayCount)
            tvLabel?.setTextColor(Color.parseColor("#8E2418"))
            tvBadge?.text = "$totalAlert"
            tvBadge?.setBackgroundColor(Color.parseColor("#8E2418"))
            tvBadge?.setTextColor(Color.WHITE)
            iconBox?.setBackgroundColor(Color.parseColor("#FDE8E4"))
        } else {
            tvLabel?.text = getString(R.string.label_notif_inbox, displayCount)
            tvLabel?.setTextColor(Color.parseColor("#241B18"))
            tvBadge?.text = "$displayCount"
            tvBadge?.setBackgroundColor(Color.parseColor("#F2ECE8"))
            tvBadge?.setTextColor(Color.parseColor("#5E524E"))
            iconBox?.setBackgroundColor(Color.parseColor("#F2ECE8"))
        }

        slot.setOnClickListener {
            showNotificationInboxSheet()
        }
    }

    private fun showNotificationInboxSheet() {
        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val defaultAmount = getString(R.string.activity_default_amount).toLongOrNull() ?: 600_000L
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        val dueList = getActiveDueRecordsForInbox()
        val hasUnread = persistedInboxList.any { !it.isRead }

        persistedInboxList.filter { !it.isRead && !it.id.startsWith("due_") && it.id.isNotBlank() }.forEach { item ->
            db.collection("kos_notifications").document(item.id).update("isRead", true)
        }
        if (hasUnread) {
            val updated = persistedInboxList.map { it.copy(isRead = true) }
            persistedInboxList.clear()
            persistedInboxList.addAll(updated)
            saveStateToPrefs()
            refreshNotificationInboxSlot()
        }

        val sheet = BottomSheetDialog(ctx)
        val mainContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding(pad, (12 * density).toInt(), pad, (24 * density).toInt())
        }

        val handle = View(ctx).apply {
            setBackgroundColor(Color.parseColor("#D6CBC1"))
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
        }
        mainContainer.addView(handle)

        val headerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_btn_terracotta)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        val tvTitle = TextView(ctx).apply {
            text = getString(R.string.title_notif_inbox)
            textSize = 18f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        val tvSub = TextView(ctx).apply {
            text = "${maxOf(persistedInboxList.size, dueList.size)} • ${dueList.size}"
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

        if (dueList.isNotEmpty() || persistedInboxList.isNotEmpty()) {
            val btnClearAll = AppCompatButton(ctx).apply {
                text = getString(R.string.btn_clear_all_notif)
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
                    dueList.forEach { rec ->
                        val customSchedule = findCustomScheduleForRecord(rec)
                        val dueDateLabel = formatPaymentScheduleDisplay(
                            dueDateText = customSchedule?.first.orEmpty(),
                            dueDateMillis = customSchedule?.second ?: 0L,
                            fallbackCreatedAt = rec.createdAt
                        )
                        persistedDismissedKeys.add("${rec.id}_$dueDateLabel")
                    }
                    persistedInboxList.filter { it.id.isNotBlank() && !it.id.startsWith("due_") }.forEach { notif ->
                        db.collection("kos_notifications").document(notif.id).delete()
                    }
                    persistedInboxList.clear()
                    saveStateToPrefs()
                    sheet.dismiss()
                    refreshNotificationInboxSlot()
                }
            }
            mainContainer.addView(btnClearAll)
        }

        val scrollView = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * density).toInt()
            )
        }
        val listContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        if (dueList.isEmpty() && persistedInboxList.isEmpty()) {
            val emptyBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_card_white)
                setPadding(pad, (24 * density).toInt(), pad, (24 * density).toInt())
            }
            val tvEmpty = TextView(ctx).apply {
                text = getString(R.string.empty_notif_title)
                textSize = 15f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(Color.parseColor("#241B18"))
            }
            val tvEmptySub = TextView(ctx).apply {
                text = getString(R.string.empty_notif_desc)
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

            dueList.forEach { rec ->
                val customSchedule = findCustomScheduleForRecord(rec)
                val dueDateLabel = formatPaymentScheduleDisplay(
                    dueDateText = customSchedule?.first.orEmpty(),
                    dueDateMillis = customSchedule?.second ?: 0L,
                    fallbackCreatedAt = rec.createdAt
                )
                val dueKey = "${rec.id}_$dueDateLabel"
                val nominal = rupiah.format(if (rec.amount > 0L) rec.amount else defaultAmount)

                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card_white)
                    setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * density).toInt() }
                    setOnClickListener {
                        sheet.dismiss()
                        openPaymentReminder(rec)
                    }
                }
                val tvItemTitle = TextView(ctx).apply {
                    text = "${rec.kosName} • ${formatRoomDisplay(rec.title)}"
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.parseColor("#8E2418"))
                }
                val tvItemMsg = TextView(ctx).apply {
                    text = "$nominal • $dueDateLabel"
                    textSize = 12f
                    setTextColor(Color.parseColor("#241B18"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                }
                val btnDeleteDue = TextView(ctx).apply {
                    text = getString(R.string.btn_confirm_delete)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.parseColor("#C62828"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = Gravity.END
                        topMargin = (6 * density).toInt()
                    }
                    setOnClickListener {
                        persistedDismissedKeys.add(dueKey)
                        saveStateToPrefs()
                        sheet.dismiss()
                        refreshNotificationInboxSlot()
                        showNotificationInboxSheet()
                    }
                }
                card.addView(tvItemTitle)
                card.addView(tvItemMsg)
                card.addView(btnDeleteDue)
                listContainer.addView(card)
            }

            persistedInboxList.filter { !it.id.startsWith("due_") }.forEach { notif ->
                val titleColor = when (notif.type) {
                    "BOOKING_CANCEL" -> Color.parseColor("#C62828")
                    "BOOKING_NEW" -> Color.parseColor("#1565C0")
                    "PAYMENT_DUE" -> Color.parseColor("#8E2418")
                    else -> Color.parseColor("#241B18")
                }
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card_white)
                    setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * density).toInt() }
                    setOnClickListener {
                        sheet.dismiss()
                        val matchedRecord = allRecords.firstOrNull {
                            it.kosName.trim().equals(notif.kosName.trim(), ignoreCase = true)
                        }
                        if (matchedRecord != null) {
                            openPaymentReminder(matchedRecord)
                        } else {
                            startActivity(Intent(ctx, PaymentReminderActivity::class.java))
                        }
                    }
                }
                val tvItemTitle = TextView(ctx).apply {
                    text = notif.title
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(titleColor)
                }
                val tvItemMsg = TextView(ctx).apply {
                    text = notif.message
                    textSize = 12f
                    setTextColor(Color.parseColor("#241B18"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                }
                val bottomRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6 * density).toInt() }
                }
                val tvItemTime = TextView(ctx).apply {
                    text = if (notif.createdAt > 0L) timeFmt.format(Date(notif.createdAt)) else "-"
                    textSize = 11f
                    setTextColor(Color.parseColor("#5E524E"))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnDeleteItem = TextView(ctx).apply {
                    text = getString(R.string.btn_confirm_delete)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.parseColor("#C62828"))
                    setOnClickListener {
                        if (notif.id.isNotBlank()) {
                            db.collection("kos_notifications").document(notif.id).delete()
                        }
                        persistedInboxList.removeAll { it.id == notif.id }
                        saveStateToPrefs()
                        sheet.dismiss()
                        refreshNotificationInboxSlot()
                        showNotificationInboxSheet()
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

        val btnOpenReminder = AppCompatButton(ctx).apply {
            text = getString(R.string.btn_open_payment_reminder)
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
                val target = getActiveDueRecordsForInbox().firstOrNull() ?: allRecords.firstOrNull()
                if (target != null) {
                    openPaymentReminder(target)
                } else {
                    startActivity(Intent(ctx, PaymentReminderActivity::class.java))
                }
            }
        }
        mainContainer.addView(btnOpenReminder)

        sheet.setContentView(mainContainer)
        sheet.show()
    }

    private fun openPaymentReminder(item: KosDailyRecord) {
        val ctx = context ?: return
        val defaultAmount = getString(R.string.activity_default_amount).toLongOrNull() ?: 600_000L
        val resolvedKosName = item.kosName.trim().ifBlank { getString(R.string.activity_default_kos_name) }
        val meta = kosMetaByName[resolvedKosName]
        val cleanRoomName = formatRoomDisplay(item.title)
        val syncedSchedule = findDisplayScheduleForRecord(item)

        val rawDueDate = syncedSchedule?.first?.ifBlank { item.dueDate } ?: item.dueDate
        val resolvedDueMillis = syncedSchedule?.second ?: 0L
        val resolvedDueDate = formatPaymentScheduleDisplay(
            dueDateText = rawDueDate,
            dueDateMillis = resolvedDueMillis,
            fallbackCreatedAt = item.createdAt
        )

        val intent = Intent(ctx, PaymentReminderActivity::class.java).apply {
            putExtra("DOC_ID", meta?.first ?: "")
            putExtra("RECORD_ID", item.id)
            putExtra("IMAGE_URL", meta?.second ?: "")
            putExtra("KOS_NAME", resolvedKosName)
            putExtra("ROOM_NAME", cleanRoomName)
            putExtra("DUE_DATE", resolvedDueDate)
            putExtra("DUE_DATE_MILLIS", resolvedDueMillis)
            putExtra("AMOUNT", if (item.amount > 0L) item.amount else defaultAmount)
        }
        startActivity(intent)
    }

    private fun showEditRecordDialog(item: KosDailyRecord) {
        val ctx = context ?: return
        if (!isCurrentUserOwnerOfRecord(item)) {
            Toast.makeText(ctx, getString(R.string.err_detail_not_owner_edit), Toast.LENGTH_SHORT).show()
            return
        }
        if (item.id.isEmpty()) return

        val density = ctx.resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val etTitle = EditText(ctx).apply {
            hint = getString(R.string.hint_record_title)
            setText(item.title)
        }
        val etAmount = EditText(ctx).apply {
            hint = getString(R.string.hint_record_amount)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(item.amount.toString())
        }
        val etDueDate = EditText(ctx).apply {
            hint = getString(R.string.hint_record_due_date)
            setText(item.dueDate)
        }

        container.addView(etTitle)
        container.addView(etAmount)
        container.addView(etDueDate)

        AlertDialog.Builder(ctx)
            .setTitle("${getString(R.string.btn_edit_kos)} ${item.recordType}")
            .setView(container)
            .setPositiveButton(getString(R.string.btn_save)) { _, _ ->
                if (!isNetworkConnected()) {
                    Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val newTitle = etTitle.text.toString().trim()
                if (newTitle.isEmpty()) {
                    Toast.makeText(ctx, getString(R.string.err_record_title_required), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val newAmount = etAmount.text.toString().trim().toLongOrNull() ?: 0L
                val newDueDate = etDueDate.text.toString().trim()

                db.collection("kos_daily_records").document(item.id)
                    .update(
                        mapOf(
                            "title" to newTitle,
                            "amount" to newAmount,
                            "dueDate" to newDueDate
                        )
                    )
                    .addOnSuccessListener {
                        Toast.makeText(ctx, getString(R.string.msg_record_updated), Toast.LENGTH_SHORT).show()
                    }
                    .addOnFailureListener {
                        Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun loadAvailableKosNames() {
        db.collection("kos_listings").get()
            .addOnSuccessListener { snap ->
                val names = mutableListOf<String>()
                kosMetaByName.clear()
                for (doc in snap.documents) {
                    val name = doc.getString("kosName")?.trim().orEmpty()
                    val img = doc.getString("imageUrl").orEmpty()
                    val owner = doc.getString("ownerId").orEmpty()
                    if (name.isNotEmpty()) {
                        if (!names.contains(name)) names.add(name)
                        if (!kosMetaByName.containsKey(name)) {
                            kosMetaByName[name] = Triple(doc.id, img, owner)
                        }
                    }
                }
                if (names.isNotEmpty()) {
                    kosNamesList.clear()
                    kosNamesList.addAll(names)
                }
                refreshSummaryAndList()
            }
    }

    private fun setupOwnerKosListener() {
        val uid = auth.currentUser?.uid ?: return
        ownerKosListener = db.collection("kos_listings")
            .whereEqualTo("ownerId", uid)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val docs = snapshots?.documents ?: emptyList()
                myKosIds = docs.map { it.id }.toSet()
                myKosNames = docs.mapNotNull { it.getString("kosName")?.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                updatePeopleCountBadge()
                refreshSummaryAndList()
            }
    }

    private fun setupIncomingBookingsListener() {
        val uid = auth.currentUser?.uid ?: return
        val bookingRecordType = getString(R.string.record_type_booking)
        incomingBookingsListener = db.collection("kos_daily_records")
            .whereEqualTo("recordType", bookingRecordType)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val bookerMap = mutableMapOf<String, Pair<String, String>>()
                val ownerMap = mutableMapOf<String, String>()
                val tenantMap = mutableMapOf<String, String>()

                val matched = snapshots?.documents
                    ?.mapNotNull { doc ->
                        val record = doc.toObject(KosDailyRecord::class.java)?.copy(id = doc.id)
                            ?: return@mapNotNull null
                        val docUserId = doc.getString("userId").orEmpty()
                        val docOwnerId = doc.getString("ownerId").orEmpty()
                        val bName = doc.getString("bookerName")
                            ?: doc.getString("bookedByName")
                            ?: doc.getString("userName")
                            ?: doc.getString("tenantName")
                            ?: ""
                        val bEmail = doc.getString("bookerEmail")
                            ?: doc.getString("bookedByEmail")
                            ?: doc.getString("userEmail")
                            ?: ""

                        bookerMap[doc.id] = Pair(bName, bEmail)
                        if (docOwnerId.isNotEmpty()) ownerMap[doc.id] = docOwnerId
                        if (docUserId.isNotEmpty()) tenantMap[doc.id] = docUserId

                        val docKosName = record.kosName.trim()
                        val belongsToMe = (docOwnerId.isNotEmpty() && docOwnerId == uid) ||
                                (myKosNames.isNotEmpty() && myKosNames.contains(docKosName))

                        if (belongsToMe) record else null
                    }
                    ?.sortedByDescending { it.createdAt }
                    ?: emptyList()

                bookerInfoByRecordId = bookerInfoByRecordId + bookerMap
                ownerIdByRecordId = ownerIdByRecordId + ownerMap
                userIdByRecordId = userIdByRecordId + tenantMap
                incomingBookingsForMyKos = matched
                updatePeopleCountBadge()
                refreshSummaryAndList()
            }
    }

    private fun updatePeopleCountBadge() {
        val currentBinding = _binding ?: return
        currentBinding.tvTotalBookingPeople.text = "${incomingBookingsForMyKos.size}"
    }

    private fun showIncomingBookingsDetailSheet() {
        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val paidStatus = getString(R.string.record_status_paid)
        val pendingStatus = getString(R.string.record_status_pending)
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        val sheet = BottomSheetDialog(ctx)
        val mainContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding(pad, (12 * density).toInt(), pad, (24 * density).toInt())
        }

        val handle = View(ctx).apply {
            setBackgroundColor(Color.parseColor("#D6CBC1"))
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
        }
        mainContainer.addView(handle)

        val totalRevenue = incomingBookingsForMyKos.sumOf { it.amount }
        val headerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_btn_terracotta)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * density).toInt() }
        }
        val tvHeroTitle = TextView(ctx).apply {
            text = getString(R.string.title_incoming_bookings)
            textSize = 18f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        val tvHeroSub = TextView(ctx).apply {
            text = "${incomingBookingsForMyKos.size} • ${rupiah.format(totalRevenue)}"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor("#FDE8E4"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (3 * density).toInt() }
        }
        headerCard.addView(tvHeroTitle)
        headerCard.addView(tvHeroSub)
        mainContainer.addView(headerCard)

        val scrollView = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (440 * density).toInt()
            )
        }
        val listContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        if (incomingBookingsForMyKos.isEmpty()) {
            val emptyBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_card_white)
                setPadding(pad, (24 * density).toInt(), pad, (24 * density).toInt())
            }
            val tvEmptyTitle = TextView(ctx).apply {
                text = getString(R.string.empty_incoming_bookings_title)
                textSize = 15f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(Color.parseColor("#241B18"))
            }
            val tvEmptyDesc = TextView(ctx).apply {
                text = getString(R.string.empty_incoming_bookings_desc)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }
            emptyBox.addView(tvEmptyTitle)
            emptyBox.addView(tvEmptyDesc)
            listContainer.addView(emptyBox)
        } else {
            incomingBookingsForMyKos.forEachIndexed { idx, item ->
                val isLunas = item.status == paidStatus
                val isOwner = isCurrentUserOwnerOfRecord(item)
                val bookerPair = bookerInfoByRecordId[item.id]
                val bookerDisplay = when {
                    bookerPair != null && bookerPair.second.isNotBlank() ->
                        "${bookerPair.first} (${bookerPair.second})"
                    bookerPair != null && bookerPair.first.isNotBlank() ->
                        bookerPair.first
                    else -> "-"
                }

                val cardColors = listOf("#E3F2FD", "#F3E5F5", "#E8F5E9", "#FFF8E1")
                val accentColors = listOf("#1565C0", "#7B1FA2", "#2E7D32", "#EF6C00")
                val badgeBg = cardColors[idx % cardColors.size]
                val badgeText = accentColors[idx % accentColors.size]

                val itemCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card_white)
                    setPadding((14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt(), (14 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (10 * density).toInt() }
                    setOnClickListener {
                        sheet.dismiss()
                        openPaymentReminder(item)
                    }
                }

                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val tvKosBadge = TextView(ctx).apply {
                    text = item.kosName
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setBackgroundColor(Color.parseColor(badgeBg))
                    setTextColor(Color.parseColor(badgeText))
                    setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tvStatusChip = TextView(ctx).apply {
                    text = if (isLunas) getString(R.string.status_paid) else getString(R.string.status_waiting_payment)
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setBackgroundColor(if (isLunas) Color.parseColor("#E8F5E9") else Color.parseColor("#FFF3E0"))
                    setTextColor(if (isLunas) Color.parseColor("#2E7D32") else Color.parseColor("#EF6C00"))
                    setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                }
                topRow.addView(tvKosBadge)
                topRow.addView(tvStatusChip)

                val tvBookerAccount = TextView(ctx).apply {
                    text = bookerDisplay
                    textSize = 12.5f
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.parseColor("#8E2418"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (8 * density).toInt() }
                }

                val tvBookerName = TextView(ctx).apply {
                    text = "#${idx + 1} • ${item.title}"
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                    setTextColor(Color.parseColor("#241B18"))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                }

                val tvPriceLine = TextView(ctx).apply {
                    val schedule = findDisplayScheduleForRecord(item)
                    val tglDaftar = formatRegisterDate(item.createdAt)
                    val tglJamBayar = formatPaymentScheduleDisplay(
                        dueDateText = schedule?.first?.ifBlank { item.dueDate } ?: item.dueDate,
                        dueDateMillis = schedule?.second ?: 0L,
                        fallbackCreatedAt = item.createdAt
                    )
                    text = "${rupiah.format(item.amount)}\n$tglDaftar  •  $tglJamBayar"
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(Color.parseColor(badgeText))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (5 * density).toInt() }
                }

                itemCard.addView(topRow)
                itemCard.addView(tvBookerAccount)
                itemCard.addView(tvBookerName)
                itemCard.addView(tvPriceLine)

                if (isOwner) {
                    val btnSetRoomSchedule = AppCompatButton(ctx).apply {
                        text = "${getString(R.string.btn_set_date)} & ${getString(R.string.btn_set_time)}"
                        isAllCaps = false
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setBackgroundResource(R.drawable.bg_card_white)
                        setTextColor(Color.parseColor("#8E2418"))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (38 * density).toInt()
                        ).apply { topMargin = (8 * density).toInt() }
                        setOnClickListener {
                            openRoomScheduleDialog(item)
                        }
                    }

                    val btnConfirm = AppCompatButton(ctx).apply {
                        text = if (isLunas) getString(R.string.btn_cancel_paid) else getString(R.string.btn_mark_paid)
                        isAllCaps = false
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setBackgroundResource(if (isLunas) R.drawable.bg_card_white else R.drawable.bg_btn_terracotta)
                        setTextColor(if (isLunas) Color.parseColor("#5D4037") else Color.WHITE)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (40 * density).toInt()
                        ).apply { topMargin = (8 * density).toInt() }
                        setOnClickListener {
                            if (!isNetworkConnected()) {
                                Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            if (item.id.isNotEmpty()) {
                                val nextStatus = if (isLunas) pendingStatus else paidStatus
                                db.collection("kos_daily_records").document(item.id)
                                    .update("status", nextStatus)
                                    .addOnSuccessListener {
                                        Toast.makeText(ctx, getString(R.string.msg_record_updated), Toast.LENGTH_SHORT).show()
                                        sheet.dismiss()
                                    }
                                    .addOnFailureListener {
                                        Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                                    }
                            }
                        }
                    }

                    itemCard.addView(btnSetRoomSchedule)
                    itemCard.addView(btnConfirm)
                }

                listContainer.addView(itemCard)
            }
        }

        scrollView.addView(listContainer)
        mainContainer.addView(scrollView)

        val btnClose = AppCompatButton(ctx).apply {
            text = getString(R.string.btn_close_booking_list)
            isAllCaps = false
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_card_white)
            setTextColor(Color.parseColor("#8E2418"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            ).apply { topMargin = (12 * density).toInt() }
            setOnClickListener { sheet.dismiss() }
        }
        mainContainer.addView(btnClose)

        sheet.setContentView(mainContainer)
        sheet.show()
    }

    private fun setupRecordsList() {
        val uid = auth.currentUser?.uid
        val currentBinding = _binding ?: return
        currentBinding.rvDailyRecords.layoutManager = LinearLayoutManager(requireContext())

        if (uid.isNullOrBlank()) {
            cancelNetworkTimeout()
            isRecordsLoading = false
            recordsErrorTitle = getString(R.string.msg_session_expired)
            recordsErrorMessage = getString(R.string.msg_session_expired_desc)
            refreshSummaryAndList()
            return
        }

        recordsListener = db.collection("kos_daily_records")
            .addSnapshotListener { snapshots, error ->
                if (_binding == null || !isAdded) return@addSnapshotListener
                cancelNetworkTimeout()
                isRecordsLoading = false

                if (error != null) {
                    if (allRecords.isEmpty()) {
                        recordsErrorTitle = getString(R.string.err_network_title)
                        recordsErrorMessage = getString(R.string.err_network_offline_detail)
                        refreshSummaryAndList()
                    }
                    context?.let {
                        Toast.makeText(it, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    }
                    return@addSnapshotListener
                }

                recordsErrorTitle = null
                recordsErrorMessage = null
                val bMap = mutableMapOf<String, Pair<String, String>>()
                val oMap = mutableMapOf<String, String>()
                val uMap = mutableMapOf<String, String>()

                allRecords = snapshots?.documents?.mapNotNull { doc ->
                    val rec = doc.toObject(KosDailyRecord::class.java)?.copy(id = doc.id)
                        ?: return@mapNotNull null
                    val docUserId = doc.getString("userId").orEmpty()
                    val docOwnerId = doc.getString("ownerId").orEmpty()
                    val bName = doc.getString("bookerName")
                        ?: doc.getString("bookedByName")
                        ?: doc.getString("userName")
                        ?: doc.getString("tenantName")
                        ?: ""
                    val bEmail = doc.getString("bookerEmail")
                        ?: doc.getString("bookedByEmail")
                        ?: doc.getString("userEmail")
                        ?: ""

                    if (bName.isNotEmpty() || bEmail.isNotEmpty()) {
                        bMap[doc.id] = Pair(bName, bEmail)
                    }
                    if (docOwnerId.isNotEmpty()) {
                        oMap[doc.id] = docOwnerId
                    }
                    if (docUserId.isNotEmpty()) {
                        uMap[doc.id] = docUserId
                    }

                    val cleanKos = rec.kosName.trim()
                    val isMineAsTenant = docUserId == uid
                    val isMineAsOwner = (docOwnerId.isNotEmpty() && docOwnerId == uid) ||
                            myKosNames.contains(cleanKos)

                    if (isMineAsTenant || isMineAsOwner) rec else null
                }?.sortedByDescending { it.createdAt } ?: emptyList()

                bookerInfoByRecordId = bookerInfoByRecordId + bMap
                ownerIdByRecordId = ownerIdByRecordId + oMap
                userIdByRecordId = userIdByRecordId + uMap
                refreshSummaryAndList()
            }
    }

    private fun applyCategoryFilter(filterIndex: Int) {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        activeCategoryFilter = filterIndex
        val isNight = ThemeManager.isDarkMode(ctx)
        val inactiveText = if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#241B18")
        val activeText = ContextCompat.getColor(ctx, android.R.color.white)

        val buttons = listOf(
            0 to currentBinding.btnFilterCatAll,
            1 to currentBinding.btnFilterCatBooking,
            2 to currentBinding.btnFilterCatFacility,
            3 to currentBinding.btnFilterCatExpense
        )
        for ((idx, btn) in buttons) {
            if (idx == filterIndex) {
                btn.setBackgroundResource(R.drawable.bg_btn_terracotta)
                btn.setTextColor(activeText)
            } else {
                btn.setBackgroundResource(R.drawable.bg_card_white)
                btn.setTextColor(inactiveText)
            }
        }
        refreshSummaryAndList()
    }

    private fun refreshSummaryAndList() {
        val currentBinding = _binding ?: return
        val paidStatus = if (isAdded) getString(R.string.record_status_paid) else "Selesai / Lunas"
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        val visibleRecords = allRecords.filter { !isReminderOnlyType(it.recordType) }
        val totalNominal = visibleRecords.sumOf { it.amount }
        val doneCount = visibleRecords.count { it.status == paidStatus }
        val pendingCount = visibleRecords.size - doneCount

        currentBinding.tvRecordTotalBadge.text = "${visibleRecords.size}"
        currentBinding.tvSummaryTotalAmount.text = rupiah.format(totalNominal)
        currentBinding.tvSummaryDoneCount.text = "$doneCount"
        currentBinding.tvSummaryPendingCount.text = "$pendingCount"

        // 1. Loading State
        if (isRecordsLoading) {
            loadingStateBox?.visibility = View.VISIBLE
            errorStateBox?.visibility = View.GONE
            currentBinding.layoutEmptyDaily.visibility = View.GONE
            currentBinding.rvDailyRecords.visibility = View.GONE
            return
        }
        loadingStateBox?.visibility = View.GONE

        // 2. Error State
        val errMsg = recordsErrorMessage
        if (!errMsg.isNullOrBlank()) {
            tvErrorStateTitle?.text = recordsErrorTitle ?: getString(R.string.err_network_title)
            tvErrorStateDetail?.text = errMsg
            errorStateBox?.visibility = View.VISIBLE
            currentBinding.layoutEmptyDaily.visibility = View.GONE
            currentBinding.rvDailyRecords.visibility = View.GONE
            return
        }
        errorStateBox?.visibility = View.GONE

        val filtered = when (activeCategoryFilter) {
            1 -> visibleRecords.filter { it.recordType.contains("Booking", ignoreCase = true) }
            2 -> visibleRecords.filter { it.recordType.contains("Fasilitas", ignoreCase = true) }
            3 -> visibleRecords.filter {
                it.recordType.contains("Pengeluaran", ignoreCase = true) ||
                        (it.recordType.contains("Tagihan", ignoreCase = true) &&
                                !it.recordType.contains("Booking", ignoreCase = true))
            }
            else -> visibleRecords
        }

        // 3. Empty State vs Data List
        currentBinding.rvDailyRecords.adapter = DailyRecordAdapter(filtered)
        currentBinding.layoutEmptyDaily.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        currentBinding.rvDailyRecords.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE

        checkAndTriggerDueNotifications()
        refreshNotificationInboxSlot()
    }

    private fun showAddRecordBottomSheet() {
        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val pendingStatus = getString(R.string.record_status_pending)

        val sheet = BottomSheetDialog(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding(pad, (14 * density).toInt(), pad, (24 * density).toInt())
        }

        val handle = View(ctx).apply {
            setBackgroundColor(Color.parseColor("#D6CBC1"))
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * density).toInt()
            }
        }

        val tvSheetTitle = TextView(ctx).apply {
            text = getString(R.string.title_add_record_sheet)
            textSize = 18f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setTextColor(Color.parseColor("#241B18"))
        }

        val tvSheetSub = TextView(ctx).apply {
            text = getString(R.string.subtitle_add_record_sheet)
            textSize = 12f
            setTextColor(Color.parseColor("#5E524E"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * density).toInt() }
        }

        val labelKos = TextView(ctx).apply {
            text = getString(R.string.label_select_kos)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#241B18"))
        }
        val spinnerKos = Spinner(ctx).apply {
            setBackgroundResource(R.drawable.bg_card_white)
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, kosNamesList)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (46 * density).toInt()
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (10 * density).toInt()
            }
        }

        val labelType = TextView(ctx).apply {
            text = getString(R.string.label_record_category)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#241B18"))
        }
        val types = listOf(
            getString(R.string.record_type_facility),
            getString(R.string.record_type_expense),
            getString(R.string.record_type_bill_reminder)
        )
        val spinnerType = Spinner(ctx).apply {
            setBackgroundResource(R.drawable.bg_card_white)
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, types)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (46 * density).toInt()
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (10 * density).toInt()
            }
        }

        val etTitle = EditText(ctx).apply {
            hint = getString(R.string.hint_record_title)
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        val etAmount = EditText(ctx).apply {
            hint = getString(R.string.hint_record_amount)
            inputType = InputType.TYPE_CLASS_NUMBER
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        val etDueDate = EditText(ctx).apply {
            hint = getString(R.string.hint_record_due_date)
            setBackgroundResource(R.drawable.bg_card_white)
            setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * density).toInt() }
        }

        val btnSave = AppCompatButton(ctx).apply {
            text = getString(R.string.btn_save_record)
            isAllCaps = false
            setBackgroundResource(R.drawable.bg_btn_terracotta)
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            )
            setOnClickListener {
                if (!isNetworkConnected()) {
                    Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(ctx, getString(R.string.err_record_title_required), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val user = auth.currentUser ?: return@setOnClickListener
                val selectedKos = spinnerKos.selectedItem.toString()
                val selectedType = spinnerType.selectedItem.toString()
                val roomKey = normalizeRoomKey(selectedKos, title)
                val syncedDate = roomSchedulesByKey[roomKey]?.first.orEmpty()
                val finalDueDate = etDueDate.text.toString().trim().ifBlank { syncedDate }
                val ownerId = kosMetaByName[selectedKos]?.third.orEmpty().ifBlank { user.uid }
                val userName = user.displayName?.takeIf { it.isNotBlank() }
                    ?: user.email?.substringBefore("@")
                    ?: getString(R.string.app_name)

                val data = hashMapOf(
                    "userId" to user.uid,
                    "ownerId" to ownerId,
                    "bookerName" to userName,
                    "bookerEmail" to user.email.orEmpty(),
                    "kosName" to selectedKos,
                    "recordType" to selectedType,
                    "title" to title,
                    "roomKey" to roomKey,
                    "amount" to (etAmount.text.toString().toLongOrNull() ?: 0L),
                    "dueDate" to finalDueDate,
                    "status" to pendingStatus,
                    "createdAt" to System.currentTimeMillis()
                )
                db.collection("kos_daily_records").add(data)
                    .addOnSuccessListener {
                        Toast.makeText(ctx, getString(R.string.msg_record_saved), Toast.LENGTH_SHORT).show()
                        sheet.dismiss()
                    }
                    .addOnFailureListener {
                        Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    }
            }
        }

        root.addView(handle)
        root.addView(tvSheetTitle)
        root.addView(tvSheetSub)
        root.addView(labelKos)
        root.addView(spinnerKos)
        root.addView(labelType)
        root.addView(spinnerType)
        root.addView(etTitle)
        root.addView(etAmount)
        root.addView(etDueDate)
        root.addView(btnSave)

        sheet.setContentView(root)
        sheet.show()
    }

    inner class DailyRecordAdapter(private val items: List<KosDailyRecord>) :
        RecyclerView.Adapter<DailyRecordAdapter.RecordVH>() {

        inner class RecordVH(val b: ItemDailyRecordBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecordVH {
            val b = ItemDailyRecordBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return RecordVH(b)
        }

        override fun onBindViewHolder(holder: RecordVH, position: Int) {
            val item = items[position]
            val ctx = holder.b.root.context
            val paidStatus = ctx.getString(R.string.record_status_paid)
            val pendingStatus = ctx.getString(R.string.record_status_pending)
            val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                maximumFractionDigits = 0
            }

            val isOwner = isCurrentUserOwnerOfRecord(item)
            val syncedSchedule = findDisplayScheduleForRecord(item)
            val rawDueDate = syncedSchedule?.first?.ifBlank { item.dueDate } ?: item.dueDate
            val rawDueMillis = syncedSchedule?.second ?: 0L

            holder.b.tvRecordTypeBadge.text = item.recordType
            holder.b.tvRecordTypeBadge.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            when {
                item.recordType.contains("Fasilitas", ignoreCase = true) -> {
                    holder.b.tvRecordTypeBadge.setBackgroundColor(Color.parseColor("#E3F2FD"))
                    holder.b.tvRecordTypeBadge.setTextColor(Color.parseColor("#1565C0"))
                }
                item.recordType.contains("Pengeluaran", ignoreCase = true) -> {
                    holder.b.tvRecordTypeBadge.setBackgroundColor(Color.parseColor("#F3E5F5"))
                    holder.b.tvRecordTypeBadge.setTextColor(Color.parseColor("#7B1FA2"))
                }
                item.recordType.contains("Pengingat", ignoreCase = true) -> {
                    holder.b.tvRecordTypeBadge.setBackgroundColor(Color.parseColor("#FFF3E0"))
                    holder.b.tvRecordTypeBadge.setTextColor(Color.parseColor("#EF6C00"))
                }
                else -> {
                    holder.b.tvRecordTypeBadge.setBackgroundColor(Color.parseColor("#FDE8E4"))
                    holder.b.tvRecordTypeBadge.setTextColor(Color.parseColor("#B83B2B"))
                }
            }

            holder.b.tvRecordKosName.text = item.kosName
            holder.b.tvRecordKosName.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

            val bookerPair = bookerInfoByRecordId[item.id]
            val bookerLabel = if (item.recordType.contains("Booking", ignoreCase = true) && bookerPair != null && bookerPair.first.isNotBlank()) {
                val emailPart = if (bookerPair.second.isNotBlank()) " (${bookerPair.second})" else ""
                "\n${bookerPair.first}$emailPart"
            } else {
                ""
            }
            holder.b.tvRecordTitle.text = "${item.title}$bookerLabel"
            holder.b.tvRecordTitle.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

            val nominalText = if (item.amount > 0) rupiah.format(item.amount) else ctx.getString(R.string.activity_zero_currency)
            val tglDaftar = formatRegisterDate(item.createdAt)
            val tglJamBayar = formatPaymentScheduleDisplay(
                dueDateText = rawDueDate,
                dueDateMillis = rawDueMillis,
                fallbackCreatedAt = item.createdAt
            )
            holder.b.tvRecordMeta.text = "$nominalText\n$tglDaftar  •  $tglJamBayar"
            holder.b.tvRecordMeta.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

            val isDone = item.status == paidStatus
            holder.b.tvRecordStatus.text = if (isDone) ctx.getString(R.string.status_paid) else ctx.getString(R.string.status_waiting_payment)
            holder.b.tvRecordStatus.setTextColor(
                if (isDone) Color.parseColor("#2E7D32") else Color.parseColor("#EF6C00")
            )

            val actionRow = holder.b.btnToggleDoneRecord.parent as? ViewGroup
            val isRoomScheduleEligible = item.recordType.contains("Booking", ignoreCase = true) ||
                    item.recordType.contains("Tagihan", ignoreCase = true)

            if (!isOwner) {
                holder.b.btnToggleDoneRecord.visibility = View.GONE
                holder.b.btnDeleteRecord.visibility = View.GONE
                actionRow?.findViewWithTag<View>("btn_room_schedule")?.visibility = View.GONE
                actionRow?.findViewWithTag<View>("btn_edit_record")?.visibility = View.GONE
            } else {
                holder.b.btnToggleDoneRecord.visibility = View.VISIBLE
                holder.b.btnDeleteRecord.visibility = View.VISIBLE

                holder.b.btnToggleDoneRecord.text = if (isDone) ctx.getString(R.string.btn_cancel_paid) else ctx.getString(R.string.btn_mark_paid)
                holder.b.btnToggleDoneRecord.setTextColor(
                    if (isDone) Color.parseColor("#5D4037") else Color.parseColor("#2E7D32")
                )

                val existingScheduleBtn = actionRow?.findViewWithTag<View>("btn_room_schedule")
                if (actionRow != null && isRoomScheduleEligible && existingScheduleBtn == null) {
                    val scheduleBtn = TextView(ctx).apply {
                        tag = "btn_room_schedule"
                        text = ctx.getString(R.string.btn_set_date)
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(Color.parseColor("#8E2418"))
                        val padH = (8 * ctx.resources.displayMetrics.density).toInt()
                        val padV = (6 * ctx.resources.displayMetrics.density).toInt()
                        setPadding(padH, padV, padH, padV)
                    }
                    val idxDelete = actionRow.indexOfChild(holder.b.btnDeleteRecord)
                    if (idxDelete >= 0) actionRow.addView(scheduleBtn, idxDelete) else actionRow.addView(scheduleBtn)
                }
                actionRow?.findViewWithTag<View>("btn_room_schedule")?.apply {
                    visibility = if (isRoomScheduleEligible) View.VISIBLE else View.GONE
                    setOnClickListener { openRoomScheduleDialog(item) }
                }

                if (actionRow != null && actionRow.findViewWithTag<View>("btn_edit_record") == null) {
                    val editBtn = TextView(ctx).apply {
                        tag = "btn_edit_record"
                        text = ctx.getString(R.string.btn_edit_kos)
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(Color.parseColor("#1565C0"))
                        val padH = (10 * ctx.resources.displayMetrics.density).toInt()
                        val padV = (6 * ctx.resources.displayMetrics.density).toInt()
                        setPadding(padH, padV, padH, padV)
                    }
                    val idxDelete = actionRow.indexOfChild(holder.b.btnDeleteRecord)
                    if (idxDelete >= 0) actionRow.addView(editBtn, idxDelete) else actionRow.addView(editBtn)
                }
                actionRow?.findViewWithTag<View>("btn_edit_record")?.apply {
                    visibility = View.VISIBLE
                    setOnClickListener { showEditRecordDialog(item) }
                }

                holder.b.btnToggleDoneRecord.setOnClickListener {
                    if (!isNetworkConnected()) {
                        Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val nextStatus = if (isDone) pendingStatus else paidStatus
                    db.collection("kos_daily_records").document(item.id)
                        .update("status", nextStatus)
                        .addOnFailureListener {
                            Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                }

                holder.b.btnDeleteRecord.setOnClickListener {
                    AlertDialog.Builder(ctx)
                        .setTitle(ctx.getString(R.string.dialog_delete_record_title))
                        .setMessage(ctx.getString(R.string.dialog_delete_record_msg, item.title))
                        .setPositiveButton(ctx.getString(R.string.btn_confirm_delete)) { _, _ ->
                            if (!isNetworkConnected()) {
                                Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                                return@setPositiveButton
                            }
                            val currentUid = auth.currentUser?.uid.orEmpty()
                            val tenantUid = userIdByRecordId[item.id].orEmpty()
                            val ownerUid = ownerIdByRecordId[item.id].orEmpty()
                                .ifBlank { kosMetaByName[item.kosName.trim()]?.third.orEmpty() }

                            db.collection("kos_daily_records").document(item.id).delete()
                                .addOnSuccessListener {
                                    if (item.recordType.contains("Booking", ignoreCase = true)) {
                                        val recipient = if (currentUid == ownerUid) tenantUid else ownerUid
                                        if (recipient.isNotBlank() && recipient != currentUid) {
                                            NotificationInboxStore.sendNotification(
                                                db = db,
                                                recipientId = recipient,
                                                type = "BOOKING_CANCEL",
                                                title = item.kosName,
                                                message = item.title,
                                                kosName = item.kosName
                                            )
                                        }
                                    }
                                }
                                .addOnFailureListener {
                                    Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                                }
                        }
                        .setNegativeButton(ctx.getString(R.string.btn_cancel), null)
                        .show()
                }
            }

            holder.b.root.setOnClickListener {
                openPaymentReminder(item)
            }
        }

        override fun getItemCount(): Int = items.size
    }

    override fun onDestroyView() {
        cancelNetworkTimeout()
        super.onDestroyView()
        recordsListener?.remove()
        incomingBookingsListener?.remove()
        ownerKosListener?.remove()
        roomSchedulesListener?.remove()
        notificationsListener?.remove()
        loadingStateBox = null
        errorStateBox = null
        tvErrorStateTitle = null
        tvErrorStateDetail = null
        _binding = null
    }
}