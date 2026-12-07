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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.cardview.widget.CardView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale

data class ReminderBookingEntry(
    val docId: String,
    val kosId: String,
    val kosName: String,
    val roomName: String,
    val ownerId: String,
    val bookedByName: String,
    val bookedByEmail: String,
    val dueDateText: String,
    val reminderTimeText: String,
    val amount: Long,
    val isPaid: Boolean,
    val reminderEnabled: Boolean,
    val imageUrl: String
)

class PaymentReminderActivity : AppCompatActivity() {

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private var remindersListener: ListenerRegistration? = null

    private lateinit var listContainer: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var tvSubtitleCount: TextView

    private var currentUid: String = ""
    private var ownedKosNames: Set<String> = emptySet()
    private var kosImageByName: Map<String, String> = emptyMap()
    private var kosIdByName: Map<String, String> = emptyMap()
    private var kosOwnerByName: Map<String, String> = emptyMap()

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    private fun makeRoundedDrawable(
        density: Float,
        radiusDp: Float,
        fillColor: Int,
        strokeColor: Int? = null,
        strokeDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke((strokeDp * density).toInt(), strokeColor)
            }
        }
    }

    private fun makeCircleDrawable(fillColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
    }

    private fun isNetworkConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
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
        isRequestCompleted = false
        val runnable = Runnable {
            if (!isRequestCompleted && !isFinishing && !isDestroyed) {
                isRequestCompleted = true
                onTimeout()
            }
        }
        activeTimeoutRunnable = runnable
        timeoutHandler.postDelayed(runnable, 6000L)
    }

    private fun cancelNetworkTimeout() {
        isRequestCompleted = true
        activeTimeoutRunnable?.let { timeoutHandler.removeCallbacks(it) }
        activeTimeoutRunnable = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applySavedTheme(this)
        super.onCreate(savedInstanceState)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()
        currentUid = auth.currentUser?.uid.orEmpty()

        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)

        val screenBg = if (isNight) Color.parseColor("#181312") else Color.parseColor("#FAF4F0")
        val textPrimary = if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#241B18")
        val textSecondary = if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E")
        val backBtnBg = if (isNight) Color.parseColor("#2D2421") else Color.parseColor("#FFFFFF")

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(screenBg)
            isFillViewport = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * density).toInt()
            setPadding(pad, pad, pad, (28 * density).toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
        }

        val btnBack = ImageButton(this).apply {
            val size = (40 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = makeCircleDrawable(backBtnBg)
            setImageResource(android.R.drawable.ic_menu_revert)
            setColorFilter(textPrimary)
            contentDescription = getString(R.string.action_back)
            setOnClickListener { finish() }
        }

        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = (12 * density).toInt()
            }
        }

        val tvHeaderTitle = TextView(this).apply {
            text = getString(R.string.title_payment_reminder)
            textSize = 18f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(textPrimary)
        }

        tvSubtitleCount = TextView(this).apply {
            text = getString(R.string.loading_payment_reminder)
            textSize = 12f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        titleColumn.addView(tvHeaderTitle)
        titleColumn.addView(tvSubtitleCount)
        headerRow.addView(btnBack)
        headerRow.addView(titleColumn)
        rootLayout.addView(headerRow)

        progressBar = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (36 * density).toInt(),
                (36 * density).toInt()
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (16 * density).toInt()
                bottomMargin = (16 * density).toInt()
            }
        }
        rootLayout.addView(progressBar)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rootLayout.addView(listContainer)

        scrollView.addView(rootLayout)
        setContentView(scrollView)

        loadReminderItems()
    }

    private fun loadReminderItems() {
        remindersListener?.remove()
        listContainer.removeAllViews()

        if (!isNetworkConnected()) {
            showErrorState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail)
            )
            return
        }

        progressBar.visibility = View.VISIBLE
        tvSubtitleCount.text = getString(R.string.loading_payment_reminder)

        startNetworkTimeout {
            remindersListener?.remove()
            showErrorState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_timeout_detail)
            )
        }

        val kosListingsCol = getString(R.string.reminder_col_kos_listings)
        db.collection(kosListingsCol).get()
            .addOnSuccessListener { kosSnaps ->
                if (isRequestCompleted) return@addOnSuccessListener
                ownedKosNames = kosSnaps.documents.filter { doc ->
                    doc.getString("ownerId").orEmpty() == currentUid
                }.mapNotNull { it.getString("kosName")?.trim() }.toSet()

                kosImageByName = kosSnaps.documents.associate { doc ->
                    doc.getString("kosName")?.trim().orEmpty() to doc.getString("imageUrl").orEmpty()
                }
                kosIdByName = kosSnaps.documents.associate { doc ->
                    doc.getString("kosName")?.trim().orEmpty() to doc.id
                }
                kosOwnerByName = kosSnaps.documents.associate { doc ->
                    doc.getString("kosName")?.trim().orEmpty() to doc.getString("ownerId").orEmpty()
                }

                attachRemindersListener()
            }
            .addOnFailureListener {
                if (isRequestCompleted) return@addOnFailureListener
                showErrorState(
                    title = getString(R.string.err_network_title),
                    detail = getString(R.string.err_network_offline_detail)
                )
            }
    }

    private fun showErrorState(
        title: String = getString(R.string.err_network_title),
        detail: String
    ) {
        cancelNetworkTimeout()
        progressBar.visibility = View.GONE
        listContainer.removeAllViews()
        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)
        val cardBg = if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF")
        val textSecondary = if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E")
        val primaryBtnBg = if (isNight) Color.parseColor("#9E2A1E") else Color.parseColor("#8E2418")

        tvSubtitleCount.text = title
        Toast.makeText(this, title, Toast.LENGTH_SHORT).show()

        val errorCard = CardView(this).apply {
            radius = 16 * density
            cardElevation = 2 * density
            setCardBackgroundColor(cardBg)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (18 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val tvErrTitle = TextView(this).apply {
            text = title
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.parseColor("#C62828"))
            gravity = Gravity.CENTER
        }

        val tvErrDesc = TextView(this).apply {
            text = detail
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * density).toInt() }
        }

        val btnRetry = AppCompatButton(this).apply {
            text = getString(R.string.btn_retry)
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = makeRoundedDrawable(density, 10f, primaryBtnBg)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (42 * density).toInt()
            ).apply { topMargin = (12 * density).toInt() }
            setOnClickListener { loadReminderItems() }
        }

        box.addView(tvErrTitle)
        box.addView(tvErrDesc)
        box.addView(btnRetry)
        errorCard.addView(box)
        listContainer.addView(errorCard)
    }

    private fun attachRemindersListener() {
        remindersListener?.remove()
        val dailyRecordsCol = getString(R.string.reminder_col_daily_records)
        val recordTypeField = getString(R.string.reminder_field_record_type)
        val bookingType = getString(R.string.reminder_type_booking)
        val paidStatus = getString(R.string.reminder_status_paid)

        remindersListener = db.collection(dailyRecordsCol)
            .whereEqualTo(recordTypeField, bookingType)
            .addSnapshotListener { recordSnaps, error ->
                if (isFinishing || isDestroyed) return@addSnapshotListener
                cancelNetworkTimeout()
                progressBar.visibility = View.GONE

                if (error != null) {
                    showErrorState(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_network_offline_detail)
                    )
                    return@addSnapshotListener
                }
                if (recordSnaps == null) {
                    renderReminderList(emptyList())
                    return@addSnapshotListener
                }

                val items = recordSnaps.documents.map { doc ->
                    val kosName = doc.getString("kosName")?.trim().orEmpty()
                    val ownerId = doc.getString("ownerId").orEmpty()
                        .ifEmpty { kosOwnerByName[kosName].orEmpty() }
                    val statusText = doc.getString("status").orEmpty()
                    val paidFlag = statusText.equals(paidStatus, ignoreCase = true)

                    val bookerName = doc.getString("bookerName")
                        ?: doc.getString("bookedByName")
                        ?: doc.getString("userName")
                        ?: ""
                    val bookerEmail = doc.getString("bookerEmail")
                        ?: doc.getString("bookedByEmail")
                        ?: doc.getString("userEmail")
                        ?: ""

                    ReminderBookingEntry(
                        docId = doc.id,
                        kosId = kosIdByName[kosName].orEmpty(),
                        kosName = kosName,
                        roomName = doc.getString("title").orEmpty(),
                        ownerId = ownerId,
                        bookedByName = bookerName,
                        bookedByEmail = bookerEmail,
                        dueDateText = doc.getString("dueDate").orEmpty(),
                        reminderTimeText = doc.getString("reminderTime").orEmpty(),
                        amount = doc.getLong("amount") ?: 0L,
                        isPaid = paidFlag,
                        reminderEnabled = doc.getBoolean("reminderEnabled") ?: true,
                        imageUrl = kosImageByName[kosName].orEmpty()
                    )
                }

                val ownerItems = items.filter {
                    it.ownerId == currentUid || ownedKosNames.contains(it.kosName)
                }
                val displayItems = if (ownerItems.isNotEmpty()) ownerItems else items

                renderReminderList(displayItems)
            }
    }

    private fun renderReminderList(entries: List<ReminderBookingEntry>) {
        listContainer.removeAllViews()
        tvSubtitleCount.text = getString(R.string.inbox_sheet_count, entries.size)

        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)

        val dailyRecordsCol = getString(R.string.reminder_col_daily_records)
        val dueDateField = getString(R.string.reminder_field_due_date)
        val reminderTimeField = getString(R.string.reminder_field_reminder_time)
        val reminderEnabledField = getString(R.string.reminder_field_reminder_enabled)
        val statusField = getString(R.string.reminder_field_status)
        val paidStatus = getString(R.string.reminder_status_paid)
        val pendingStatus = getString(R.string.reminder_status_pending)
        val timeFormatPattern = getString(R.string.reminder_time_format)
        val docIdExtra = getString(R.string.extra_doc_id)

        val cardBg = if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF")
        val textPrimary = if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#241B18")
        val textSecondary = if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E")
        val maroonColor = if (isNight) Color.parseColor("#E87464") else Color.parseColor("#8E2418")
        val secondaryBtnBg = if (isNight) Color.parseColor("#2D2421") else Color.parseColor("#FFFFFF")
        val secondaryBtnStroke = if (isNight) Color.parseColor("#4A3B36") else Color.parseColor("#E5D8D0")
        val primaryBtnBg = if (isNight) Color.parseColor("#9E2A1E") else Color.parseColor("#8E2418")
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        if (entries.isEmpty()) {
            val emptyCard = CardView(this).apply {
                radius = 16 * density
                cardElevation = 2 * density
                setCardBackgroundColor(cardBg)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val pad = (20 * density).toInt()
                setPadding(pad, pad, pad, pad)
            }
            val tvEmptyTitle = TextView(this).apply {
                text = getString(R.string.empty_reminder_title)
                textSize = 15f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(textPrimary)
                gravity = Gravity.CENTER
            }
            val tvEmpty = TextView(this).apply {
                text = getString(R.string.empty_reminder_desc)
                textSize = 12.5f
                setTextColor(textSecondary)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }
            emptyBox.addView(tvEmptyTitle)
            emptyBox.addView(tvEmpty)
            emptyCard.addView(emptyBox)
            listContainer.addView(emptyCard)
            return
        }

        entries.forEachIndexed { index, entry ->
            val canManage = currentUid.isNotEmpty() &&
                    (entry.ownerId == currentUid || ownedKosNames.contains(entry.kosName))

            var currentDate = entry.dueDateText
            var currentTime = entry.reminderTimeText
            var paidState = entry.isPaid
            var enabledState = entry.reminderEnabled

            val card = CardView(this).apply {
                radius = 16 * density
                cardElevation = 2 * density
                setCardBackgroundColor(cardBg)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (14 * density).toInt()
                }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (14 * density).toInt()
                setPadding(pad, pad, pad, pad)
            }

            val ivKos = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (125 * density).toInt()
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
                if (entry.imageUrl.isNotEmpty()) {
                    Glide.with(this@PaymentReminderActivity)
                        .load(entry.imageUrl)
                        .placeholder(R.drawable.bg_building_welcome)
                        .error(R.drawable.bg_building_welcome)
                        .into(this)
                } else {
                    setImageResource(R.drawable.bg_building_welcome)
                }
            }

            val tvStatus = TextView(this).apply {
                text = if (paidState) getString(R.string.status_paid) else getString(R.string.status_waiting_payment)
                textSize = 12f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(if (paidState) Color.parseColor("#1E7E43") else Color.parseColor("#B45309"))
            }

            val tvTitle = TextView(this).apply {
                text = "#${index + 1} • ${entry.kosName}"
                textSize = 16f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val accountDisplay = if (entry.bookedByEmail.isNotBlank()) {
                "${entry.bookedByName} (${entry.bookedByEmail})"
            } else {
                entry.bookedByName
            }

            val tvAccount = TextView(this).apply {
                text = accountDisplay
                textSize = 12.5f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(maroonColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (3 * density).toInt() }
            }

            val tvRoom = TextView(this).apply {
                text = entry.roomName
                textSize = 12.5f
                setTextColor(textSecondary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * density).toInt() }
            }

            val tvSchedule = TextView(this).apply {
                text = "$currentDate • $currentTime"
                textSize = 12.5f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val tvAmount = TextView(this).apply {
                text = rupiah.format(entry.amount)
                textSize = 16f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(maroonColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }

            box.addView(ivKos)
            box.addView(tvStatus)
            box.addView(tvTitle)
            box.addView(tvAccount)
            box.addView(tvRoom)
            box.addView(tvSchedule)
            box.addView(tvAmount)

            if (canManage) {
                val dateTimeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (10 * density).toInt() }
                }

                val btnPickDate = AppCompatButton(this).apply {
                    text = getString(R.string.btn_set_date)
                    isAllCaps = false
                    textSize = 12f
                    setTextColor(textPrimary)
                    background = makeRoundedDrawable(density, 10f, secondaryBtnBg, secondaryBtnStroke, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        (42 * density).toInt(),
                        1f
                    ).apply { marginEnd = (6 * density).toInt() }
                    setOnClickListener {
                        if (!isNetworkConnected()) {
                            Toast.makeText(
                                this@PaymentReminderActivity,
                                getString(R.string.err_network_title),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        val cal = Calendar.getInstance()
                        DatePickerDialog(
                            this@PaymentReminderActivity,
                            { _, y, m, d ->
                                val shortMonths = DateFormatSymbols(Locale("id", "ID")).shortMonths
                                val monthLabel = shortMonths.getOrNull(m)?.replace(".", "")?.trim().orEmpty()
                                currentDate = "$d $monthLabel $y"
                                tvSchedule.text = "$currentDate • $currentTime"
                                if (entry.docId.isNotEmpty()) {
                                    db.collection(dailyRecordsCol).document(entry.docId)
                                        .update(dueDateField, currentDate)
                                        .addOnFailureListener {
                                            Toast.makeText(
                                                this@PaymentReminderActivity,
                                                getString(R.string.err_network_title),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                }
                            },
                            cal.get(Calendar.YEAR),
                            cal.get(Calendar.MONTH),
                            cal.get(Calendar.DAY_OF_MONTH)
                        ).show()
                    }
                }

                val btnPickTime = AppCompatButton(this).apply {
                    text = getString(R.string.btn_set_time)
                    isAllCaps = false
                    textSize = 12f
                    setTextColor(textPrimary)
                    background = makeRoundedDrawable(density, 10f, secondaryBtnBg, secondaryBtnStroke, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        (42 * density).toInt(),
                        1f
                    ).apply { marginStart = (6 * density).toInt() }
                    setOnClickListener {
                        if (!isNetworkConnected()) {
                            Toast.makeText(
                                this@PaymentReminderActivity,
                                getString(R.string.err_network_title),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        val cal = Calendar.getInstance()
                        TimePickerDialog(
                            this@PaymentReminderActivity,
                            { _, hourOfDay, minute ->
                                currentTime = String.format(Locale.US, timeFormatPattern, hourOfDay, minute)
                                tvSchedule.text = "$currentDate • $currentTime"
                                if (entry.docId.isNotEmpty()) {
                                    db.collection(dailyRecordsCol).document(entry.docId)
                                        .update(reminderTimeField, currentTime)
                                        .addOnFailureListener {
                                            Toast.makeText(
                                                this@PaymentReminderActivity,
                                                getString(R.string.err_network_title),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                }
                            },
                            cal.get(Calendar.HOUR_OF_DAY),
                            cal.get(Calendar.MINUTE),
                            true
                        ).show()
                    }
                }

                dateTimeRow.addView(btnPickDate)
                dateTimeRow.addView(btnPickTime)
                box.addView(dateTimeRow)

                val btnToggleReminder = AppCompatButton(this).apply {
                    text = if (enabledState) {
                        getString(R.string.btn_disable_reminder)
                    } else {
                        getString(R.string.btn_enable_reminder)
                    }
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = makeRoundedDrawable(density, 10f, primaryBtnBg)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (42 * density).toInt()
                    ).apply { topMargin = (8 * density).toInt() }
                    setOnClickListener {
                        if (!isNetworkConnected()) {
                            Toast.makeText(
                                this@PaymentReminderActivity,
                                getString(R.string.err_network_title),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        enabledState = !enabledState
                        text = if (enabledState) {
                            getString(R.string.btn_disable_reminder)
                        } else {
                            getString(R.string.btn_enable_reminder)
                        }
                        if (entry.docId.isNotEmpty()) {
                            db.collection(dailyRecordsCol).document(entry.docId)
                                .update(reminderEnabledField, enabledState)
                                .addOnFailureListener {
                                    Toast.makeText(
                                        this@PaymentReminderActivity,
                                        getString(R.string.err_network_title),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                        }
                    }
                }

                val btnMarkPaid = AppCompatButton(this).apply {
                    text = if (paidState) {
                        getString(R.string.btn_cancel_paid)
                    } else {
                        getString(R.string.btn_mark_paid)
                    }
                    isAllCaps = false
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    background = makeRoundedDrawable(density, 10f, primaryBtnBg)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (44 * density).toInt()
                    ).apply { topMargin = (8 * density).toInt() }
                    setOnClickListener {
                        if (!isNetworkConnected()) {
                            Toast.makeText(
                                this@PaymentReminderActivity,
                                getString(R.string.err_network_title),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        paidState = !paidState
                        if (paidState) {
                            tvStatus.text = getString(R.string.status_paid)
                            tvStatus.setTextColor(Color.parseColor("#1E7E43"))
                            text = getString(R.string.btn_cancel_paid)
                        } else {
                            tvStatus.text = getString(R.string.status_waiting_payment)
                            tvStatus.setTextColor(Color.parseColor("#B45309"))
                            text = getString(R.string.btn_mark_paid)
                        }
                        if (entry.docId.isNotEmpty()) {
                            val nextStatus = if (paidState) paidStatus else pendingStatus
                            db.collection(dailyRecordsCol).document(entry.docId)
                                .update(statusField, nextStatus)
                                .addOnFailureListener {
                                    Toast.makeText(
                                        this@PaymentReminderActivity,
                                        getString(R.string.err_network_title),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                        }
                    }
                }

                box.addView(btnToggleReminder)
                box.addView(btnMarkPaid)
            }

            if (entry.kosId.isNotEmpty()) {
                val btnDetail = AppCompatButton(this).apply {
                    text = getString(R.string.btn_view_detail_kos)
                    isAllCaps = false
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextColor(textPrimary)
                    background = makeRoundedDrawable(density, 10f, secondaryBtnBg, secondaryBtnStroke, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (42 * density).toInt()
                    ).apply { topMargin = (8 * density).toInt() }
                    setOnClickListener {
                        startActivity(Intent(this@PaymentReminderActivity, DetailKosActivity::class.java).apply {
                            putExtra(docIdExtra, entry.kosId)
                        })
                    }
                }
                box.addView(btnDetail)
            }

            card.addView(box)
            listContainer.addView(card)
        }
    }

    override fun onDestroy() {
        cancelNetworkTimeout()
        super.onDestroy()
        remindersListener?.remove()
        remindersListener = null
    }
}