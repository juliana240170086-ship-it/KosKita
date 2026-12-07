package com.juliana.koskita

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.juliana.koskita.databinding.ActivityBookingKosBinding
import com.juliana.koskita.databinding.DialogPaymentBookingBinding
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.util.Locale

class BookingKosActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBookingKosBinding
    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore

    private var docId: String = ""
    private var ownerId: String = ""
    private var isOwner: Boolean = false
    private var kosName: String = ""
    private var defaultKosImage: String = ""
    private var fallbackPrice: Long = 600000L
    private var roomList: MutableList<RoomTypeItem> = mutableListOf()
    private val bookedRoomNames = mutableSetOf<String>()
    private val myBookedRoomNames = mutableSetOf<String>()
    private var selectedIndex: Int = 0
    private var selectedMonths: Int = 1

    private var kosRoomListener: ListenerRegistration? = null
    private var dailyBookingListener: ListenerRegistration? = null

    private val cardViews = mutableListOf<LinearLayout>()
    private val checkViews = mutableListOf<ImageView>()

    private var dialogPreviewImageView: ImageView? = null
    private var dialogTempImageData: String = ""

    private var loadingBox: LinearLayout? = null
    private var tvLoadingText: TextView? = null
    private var stateCard: LinearLayout? = null
    private var tvStateTitle: TextView? = null
    private var tvStateDesc: TextView? = null
    private var btnRetryAction: AppCompatButton? = null
    private var retryCallback: (() -> Unit)? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    private val pickRoomDialogGallery =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let {
                try {
                    val inputStream = contentResolver.openInputStream(it)
                    val originalBitmap = BitmapFactory.decodeStream(inputStream)
                    inputStream?.close()
                    if (originalBitmap != null) {
                        val resized = resizeBitmap(originalBitmap, 520)
                        dialogPreviewImageView?.setImageBitmap(resized)
                        dialogTempImageData = bitmapToBase64DataUrl(resized)
                    }
                } catch (_: Exception) {
                    Toast.makeText(this, getString(R.string.err_photo_load_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }

    private val takeRoomDialogCamera =
        registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
            bitmap?.let {
                val resized = resizeBitmap(it, 520)
                dialogPreviewImageView?.setImageBitmap(resized)
                dialogTempImageData = bitmapToBase64DataUrl(resized)
            }
        }

    private fun resizeBitmap(source: Bitmap, maxDimension: Int): Bitmap {
        val width = source.width
        val height = source.height
        if (width <= maxDimension && height <= maxDimension) return source
        val ratio = width.toFloat() / height.toFloat()
        val newWidth: Int
        val newHeight: Int
        if (width > height) {
            newWidth = maxDimension
            newHeight = (maxDimension / ratio).toInt()
        } else {
            newHeight = maxDimension
            newWidth = (maxDimension * ratio).toInt()
        }
        return Bitmap.createScaledBitmap(source, newWidth, newHeight, true)
    }

    private fun bitmapToBase64DataUrl(bitmap: Bitmap): String {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 60, stream)
        val base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$base64"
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

    private fun normalizeRoomKey(name: String): String {
        return name.trim().lowercase(Locale.ROOT)
    }

    private fun isRoomBooked(roomName: String): Boolean {
        return bookedRoomNames.contains(normalizeRoomKey(roomName))
    }

    private fun isBookedByCurrentUser(roomName: String): Boolean {
        return myBookedRoomNames.contains(normalizeRoomKey(roomName))
    }

    private fun firstAvailableRoomIndex(): Int {
        return roomList.indexOfFirst { !isRoomBooked(it.roomName) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applySavedTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityBookingKosBinding.inflate(layoutInflater)
        setContentView(binding.root)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        setupStateViews()

        docId = intent.getStringExtra("DOC_ID") ?: ""
        ownerId = intent.getStringExtra("OWNER_ID") ?: ""
        kosName = intent.getStringExtra("KOS_NAME") ?: getString(R.string.booking_default_kos_name)
        val distance = intent.getStringExtra("DISTANCE") ?: getString(R.string.detail_check_map_hint)
        val rating = intent.getDoubleExtra("RATING", 4.8)
        defaultKosImage = intent.getStringExtra("IMAGE_URL") ?: ""
        fallbackPrice = intent.getLongExtra("PRICE", 600000L)

        val currentUid = auth.currentUser?.uid ?: ""
        isOwner = ownerId.isNotEmpty() && ownerId == currentUid
        binding.btnAddRoomInBooking.visibility = if (isOwner) View.VISIBLE else View.GONE

        binding.tvBookingKosName.text = kosName
        binding.tvBookingDistance.text = distance
        binding.tvBookingRating.text = rating.toString()

        if (defaultKosImage.isNotEmpty()) {
            Glide.with(this)
                .load(defaultKosImage)
                .placeholder(R.drawable.bg_building_welcome)
                .into(binding.ivBookingPhoto)
        }

        @Suppress("UNCHECKED_CAST")
        val incomingRooms = intent.getSerializableExtra("ROOM_TYPES") as? ArrayList<RoomTypeItem>
        roomList = when {
            !incomingRooms.isNullOrEmpty() -> incomingRooms.toMutableList()
            fallbackPrice > 0L -> mutableListOf(
                RoomTypeItem(getString(R.string.booking_default_room_a), fallbackPrice, getString(R.string.hint_facilities), defaultKosImage),
                RoomTypeItem(getString(R.string.booking_default_room_b), fallbackPrice + 50000L, getString(R.string.hint_facilities), defaultKosImage),
                RoomTypeItem(getString(R.string.booking_default_room_c), fallbackPrice + 100000L, getString(R.string.hint_facilities), defaultKosImage)
            )
            else -> mutableListOf()
        }

        renderRoomCards()
        selectRoomIndex(0)

        observeKosRoomsFromFirestore()

        binding.btnBackBooking.setOnClickListener { finish() }
        binding.btnAddRoomInBooking.setOnClickListener {
            if (!isOwner) {
                Toast.makeText(this, getString(R.string.err_not_owner_edit), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showRoomEditorDialog(editIndex = null)
        }
        binding.btnDur1.setOnClickListener { selectDuration(1) }
        binding.btnDur3.setOnClickListener { selectDuration(3) }
        binding.btnDur6.setOnClickListener { selectDuration(6) }

        binding.btnConfirmBooking.setOnClickListener {
            showPaymentConfirmationDialog()
        }
    }

    private fun observeKosRoomsFromFirestore() {
        val currentUid = auth.currentUser?.uid ?: ""

        if (docId.isNotBlank()) {
            kosRoomListener?.remove()
            kosRoomListener = db.collection("kos_listings").document(docId)
                .addSnapshotListener { doc, _ ->
                    if (doc == null || !doc.exists() || isFinishing || isDestroyed) return@addSnapshotListener
                    applyKosDocumentState(doc.data, currentUid)
                }
        } else if (kosName.isNotBlank()) {
            db.collection("kos_listings")
                .whereEqualTo("kosName", kosName.trim())
                .limit(1)
                .get()
                .addOnSuccessListener { snap ->
                    val doc = snap.documents.firstOrNull() ?: return@addOnSuccessListener
                    docId = doc.id
                    observeKosRoomsFromFirestore()
                }
        }

        observeBookedRoomsFromDailyRecords(currentUid)
    }

    private fun extractRoomNameFromBookingRecord(docMap: Map<String, Any>): String {
        val directRoom = docMap["roomName"]?.toString()?.trim().orEmpty()
        if (directRoom.isNotEmpty()) return directRoom

        val recordType = docMap["recordType"]?.toString().orEmpty()
        val title = docMap["title"]?.toString().orEmpty()
        if (!recordType.contains(getString(R.string.nav_bill), ignoreCase = true) &&
            !title.contains(getString(R.string.nav_bill), ignoreCase = true)
        ) {
            return ""
        }

        for (room in roomList) {
            if (room.roomName.isNotBlank() && title.contains(room.roomName, ignoreCase = true)) {
                return room.roomName.trim()
            }
        }
        return ""
    }

    private fun observeBookedRoomsFromDailyRecords(currentUid: String) {
        if (kosName.isBlank()) return
        dailyBookingListener?.remove()
        val cancelledLabel = getString(R.string.booking_status_cancelled)
        dailyBookingListener = db.collection("kos_daily_records")
            .whereEqualTo("kosName", kosName.trim())
            .addSnapshotListener { snapshots, _ ->
                if (snapshots == null || isFinishing || isDestroyed) return@addSnapshotListener

                val activeBookedFromRecords = mutableSetOf<String>()
                val activeMineFromRecords = mutableSetOf<String>()

                for (doc in snapshots.documents) {
                    val data = doc.data ?: continue
                    val status = data["status"]?.toString().orEmpty()
                    if (status.equals(cancelledLabel, ignoreCase = true)) continue

                    val roomFromRecord = extractRoomNameFromBookingRecord(data)
                    if (roomFromRecord.isNotEmpty()) {
                        val key = normalizeRoomKey(roomFromRecord)
                        activeBookedFromRecords.add(key)
                        if (currentUid.isNotEmpty() && data["userId"]?.toString() == currentUid) {
                            activeMineFromRecords.add(key)
                        }
                    }
                }

                bookedRoomNames.addAll(activeBookedFromRecords)
                myBookedRoomNames.clear()
                myBookedRoomNames.addAll(activeMineFromRecords)

                renderRoomCards()
                selectRoomIndex(selectedIndex)
            }
    }

    private fun applyKosDocumentState(data: Map<String, Any>?, currentUid: String) {
        if (data == null) return

        val resolvedOwner = (data["ownerId"] as? String).orEmpty()
        if (resolvedOwner.isNotBlank()) {
            ownerId = resolvedOwner
            isOwner = currentUid.isNotEmpty() && ownerId == currentUid
            binding.btnAddRoomInBooking.visibility = if (isOwner) View.VISIBLE else View.GONE
        }

        bookedRoomNames.clear()
        val rawBooked = data["bookedRooms"] as? List<*>
        rawBooked?.forEach { item ->
            val roomName = item?.toString()?.trim().orEmpty()
            if (roomName.isNotEmpty()) {
                bookedRoomNames.add(normalizeRoomKey(roomName))
            }
        }

        val rawRoomTypes = data["roomTypes"] as? List<*>
        if (!rawRoomTypes.isNullOrEmpty()) {
            val parsedRooms = mutableListOf<RoomTypeItem>()
            for (entry in rawRoomTypes) {
                val map = entry as? Map<*, *> ?: continue
                val rName = map["roomName"]?.toString()?.trim().orEmpty()
                if (rName.isEmpty()) continue
                val rPrice = (map["roomPrice"] as? Number)?.toLong() ?: fallbackPrice
                val rFac = map["roomFacilities"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.hint_facilities)
                val rImg = map["roomImageUrl"]?.toString().orEmpty()
                parsedRooms.add(RoomTypeItem(rName, rPrice, rFac, rImg))
            }
            if (parsedRooms.isNotEmpty()) {
                roomList = parsedRooms
            }
        }

        val targetIndex = when {
            roomList.isEmpty() -> 0
            selectedIndex in roomList.indices && !isRoomBooked(roomList[selectedIndex].roomName) -> selectedIndex
            else -> firstAvailableRoomIndex().coerceAtLeast(0)
        }

        renderRoomCards()
        selectRoomIndex(targetIndex)
    }

    private fun setupStateViews() {
        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)
        val parentGroup = binding.btnConfirmBooking.parent as? ViewGroup ?: return
        val confirmIdx = parentGroup.indexOfChild(binding.btnConfirmBooking).coerceAtLeast(0)

        if (loadingBox == null) {
            val lBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = (14 * density).toInt()
                setPadding(pad, pad, pad, pad)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
            }

            val pb = ProgressBar(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (32 * density).toInt(),
                    (32 * density).toInt()
                )
            }

            val tvLoad = TextView(this).apply {
                text = getString(R.string.loading_default)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }

            lBox.addView(pb)
            lBox.addView(tvLoad)
            parentGroup.addView(lBox, confirmIdx)
            loadingBox = lBox
            tvLoadingText = tvLoad
        }

        if (stateCard == null) {
            val sCard = LinearLayout(this).apply {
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
                ).apply { bottomMargin = (10 * density).toInt() }
            }

            val titleTv = TextView(this).apply {
                textSize = 14f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.parseColor("#C62828"))
                gravity = Gravity.CENTER
            }

            val descTv = TextView(this).apply {
                textSize = 12f
                setTextColor(if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#5E524E"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val retryBtn = AppCompatButton(this).apply {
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
                    retryCallback?.invoke()
                }
            }

            sCard.addView(titleTv)
            sCard.addView(descTv)
            sCard.addView(retryBtn)

            parentGroup.addView(sCard, confirmIdx)
            stateCard = sCard
            tvStateTitle = titleTv
            tvStateDesc = descTv
            btnRetryAction = retryBtn
        }
    }

    private fun setBookingLoading(isLoading: Boolean, message: String = getString(R.string.loading_default)) {
        loadingBox?.visibility = if (isLoading) View.VISIBLE else View.GONE
        tvLoadingText?.text = message
        val hasAvailableRoom = firstAvailableRoomIndex() != -1
        binding.btnConfirmBooking.isEnabled = !isLoading && hasAvailableRoom
    }

    private fun hideBookingStateCard() {
        stateCard?.visibility = View.GONE
        retryCallback = null
    }

    private fun showBookingState(
        title: String,
        detail: String,
        isEmptyState: Boolean = false,
        onRetry: (() -> Unit)? = null
    ) {
        cancelNetworkTimeout()
        setBookingLoading(false)
        retryCallback = onRetry
        tvStateTitle?.text = title
        tvStateTitle?.setTextColor(
            if (isEmptyState) ContextCompat.getColor(this, R.color.text_primary)
            else Color.parseColor("#C62828")
        )
        tvStateDesc?.text = detail
        btnRetryAction?.visibility = if (onRetry != null) View.VISIBLE else View.GONE
        stateCard?.visibility = View.VISIBLE
        if (!isEmptyState) {
            Toast.makeText(this, title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderRoomCards() {
        val container = binding.layoutRoomSelectionContainer
        container.removeAllViews()
        cardViews.clear()
        checkViews.clear()

        val density = resources.displayMetrics.density
        val pad = (10 * density).toInt()
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        if (roomList.isEmpty()) {
            binding.btnConfirmBooking.isEnabled = false
            binding.tvSelectedRoomHeader.text = getString(R.string.empty_data_home)
            binding.tvSelectedRoomFacilities.text = getString(R.string.hint_facilities)
            binding.tvTotalPayment.text = rupiah.format(0L)

            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_card_white)
                setPadding((16 * density).toInt(), (18 * density).toInt(), (16 * density).toInt(), (18 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val tvEmptyTitle = TextView(this).apply {
                text = getString(R.string.empty_data_home)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@BookingKosActivity, R.color.text_primary))
                gravity = Gravity.CENTER
            }

            val tvEmptyDesc = TextView(this).apply {
                text = getString(R.string.hint_facilities)
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@BookingKosActivity, R.color.text_secondary))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            emptyBox.addView(tvEmptyTitle)
            emptyBox.addView(tvEmptyDesc)

            if (isOwner) {
                val btnAddEmpty = AppCompatButton(this).apply {
                    text = getString(R.string.btn_add_kos)
                    isAllCaps = false
                    textSize = 12.5f
                    setTextColor(Color.WHITE)
                    setBackgroundResource(R.drawable.bg_btn_terracotta)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        (38 * density).toInt()
                    ).apply { topMargin = (10 * density).toInt() }
                    setOnClickListener { showRoomEditorDialog(editIndex = null) }
                }
                emptyBox.addView(btnAddEmpty)
            }

            container.addView(emptyBox)
            return
        }

        val availableIdx = firstAvailableRoomIndex()
        val hasAvailableRoom = availableIdx != -1
        if (hasAvailableRoom && (selectedIndex !in roomList.indices || isRoomBooked(roomList[selectedIndex].roomName))) {
            selectedIndex = availableIdx
        }

        binding.btnConfirmBooking.isEnabled = hasAvailableRoom
        binding.btnConfirmBooking.alpha = if (hasAvailableRoom) 1.0f else 0.5f

        roomList.forEachIndexed { index, room ->
            val booked = isRoomBooked(room.roomName)
            val bookedByMe = isBookedByCurrentUser(room.roomName)
            val isSelected = !booked && index == selectedIndex

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad, pad, pad)
                setBackgroundResource(if (isSelected) R.drawable.bg_btn_terracotta else R.drawable.bg_card_white)
                alpha = if (booked) 0.58f else 1.0f
                isEnabled = !booked
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
            }

            val thumbCard = CardView(this).apply {
                radius = 10 * density
                cardElevation = 0f
                layoutParams = LinearLayout.LayoutParams((82 * density).toInt(), (64 * density).toInt())
            }
            val ivRoom = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.bg_building_welcome)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            }
            val imgSource = room.roomImageUrl.ifEmpty { defaultKosImage }
            if (imgSource.isNotEmpty()) {
                Glide.with(this)
                    .load(imgSource)
                    .placeholder(R.drawable.bg_building_welcome)
                    .into(ivRoom)
            }
            thumbCard.addView(ivRoom)
            card.addView(thumbCard)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (12 * density).toInt()
                    marginEnd = (6 * density).toInt()
                }
            }
            val tvName = TextView(this).apply {
                text = if (booked) {
                    getString(R.string.booking_room_booked_format, room.roomName, getString(R.string.room_status_booked_label))
                } else {
                    room.roomName
                }
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    if (booked) Color.parseColor("#8E807B")
                    else ContextCompat.getColor(this@BookingKosActivity, R.color.text_primary)
                )
            }
            val tvPrice = TextView(this).apply {
                text = if (booked) getString(R.string.room_status_booked_subtitle) else rupiah.format(room.roomPrice)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    if (booked) Color.parseColor("#C62828")
                    else ContextCompat.getColor(this@BookingKosActivity, R.color.banner_red)
                )
            }
            val tvFac = TextView(this).apply {
                text = room.roomFacilities
                textSize = 11f
                maxLines = 2
                setTextColor(ContextCompat.getColor(this@BookingKosActivity, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * density).toInt() }
            }
            textCol.addView(tvName)
            textCol.addView(tvPrice)
            textCol.addView(tvFac)

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }
            var hasAction = false

            if (isOwner) {
                val tvEditRoom = TextView(this).apply {
                    text = getString(R.string.btn_edit_kos)
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(this@BookingKosActivity, R.color.primary_terracotta))
                    setOnClickListener {
                        showRoomEditorDialog(editIndex = index)
                    }
                }
                actionRow.addView(tvEditRoom)
                hasAction = true
            }

            if (booked && (bookedByMe || isOwner)) {
                val cancelLabel = getString(R.string.booking_btn_cancel)
                val tvCancelBooking = TextView(this).apply {
                    text = if (hasAction) {
                        getString(R.string.booking_action_sep_cancel_format, cancelLabel)
                    } else {
                        cancelLabel
                    }
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#C62828"))
                    if (hasAction) {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = (10 * density).toInt() }
                    }
                    setOnClickListener {
                        confirmCancelBooking(room.roomName)
                    }
                }
                actionRow.addView(tvCancelBooking)
                hasAction = true
            }

            if (hasAction) {
                textCol.addView(actionRow)
            }

            card.addView(textCol)

            val ivCheck = ImageView(this).apply {
                setImageResource(android.R.drawable.checkbox_on_background)
                setColorFilter(ContextCompat.getColor(this@BookingKosActivity, R.color.banner_red))
                visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
                layoutParams = LinearLayout.LayoutParams((24 * density).toInt(), (24 * density).toInt())
            }
            card.addView(ivCheck)

            cardViews.add(card)
            checkViews.add(ivCheck)
            container.addView(card)

            if (!booked) {
                card.setOnClickListener {
                    selectRoomIndex(index)
                }
            }
        }
    }

    private fun selectRoomIndex(newIndex: Int) {
        if (roomList.isEmpty()) return

        val availableIdx = firstAvailableRoomIndex()
        if (availableIdx == -1) {
            val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                maximumFractionDigits = 0
            }
            cardViews.forEachIndexed { idx, card ->
                card.setBackgroundResource(R.drawable.bg_card_white)
                checkViews[idx].visibility = View.INVISIBLE
            }
            binding.tvSelectedRoomHeader.text = getString(R.string.room_all_booked_title, kosName)
            binding.tvSelectedRoomFacilities.text = getString(R.string.room_all_booked_desc)
            binding.tvTotalPayment.text = rupiah.format(0L)
            binding.btnConfirmBooking.isEnabled = false
            return
        }

        selectedIndex = if (newIndex in roomList.indices && !isRoomBooked(roomList[newIndex].roomName)) {
            newIndex
        } else {
            availableIdx
        }

        cardViews.forEachIndexed { idx, card ->
            val booked = isRoomBooked(roomList[idx].roomName)
            val isSelected = !booked && idx == selectedIndex
            card.setBackgroundResource(if (isSelected) R.drawable.bg_btn_terracotta else R.drawable.bg_card_white)
            checkViews[idx].visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
        }

        val currentRoom = roomList[selectedIndex]
        val roomImg = currentRoom.roomImageUrl.ifEmpty { defaultKosImage }
        if (roomImg.isNotEmpty()) {
            Glide.with(this)
                .load(roomImg)
                .placeholder(R.drawable.bg_building_welcome)
                .into(binding.ivBookingPhoto)
        }
        binding.tvSelectedRoomHeader.text = currentRoom.roomName
        binding.tvSelectedRoomFacilities.text = currentRoom.roomFacilities
        binding.btnConfirmBooking.isEnabled = true

        updateTotalDisplay()
    }

    private fun confirmCancelBooking(roomName: String) {
        if (roomName.isBlank()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.booking_dialog_cancel_title))
            .setMessage(getString(R.string.booking_dialog_cancel_msg, roomName, kosName))
            .setPositiveButton(getString(R.string.booking_btn_cancel)) { _, _ ->
                cancelBookingInFirestore(roomName)
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun cancelBookingInFirestore(roomName: String) {
        val currentUser = auth.currentUser ?: return
        if (!isNetworkConnected()) {
            showBookingState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isEmptyState = false,
                onRetry = { cancelBookingInFirestore(roomName) }
            )
            return
        }

        hideBookingStateCard()
        setBookingLoading(true, getString(R.string.loading_default))

        val cancelledStatus = getString(R.string.booking_status_cancelled)
        val releaseRoomTask = if (docId.isNotBlank()) {
            db.collection("kos_listings").document(docId)
                .update("bookedRooms", FieldValue.arrayRemove(roomName))
        } else {
            null
        }

        db.collection("kos_daily_records")
            .whereEqualTo("kosName", kosName.trim())
            .get()
            .addOnSuccessListener { snap ->
                for (doc in snap.documents) {
                    val data = doc.data ?: continue
                    val recordRoom = extractRoomNameFromBookingRecord(data)
                    if (!recordRoom.equals(roomName.trim(), ignoreCase = true)) continue

                    val recordUserId = data["userId"]?.toString().orEmpty()
                    val recordOwnerId = data["ownerId"]?.toString().orEmpty()
                    if (recordUserId == currentUser.uid || recordOwnerId == currentUser.uid || isOwner) {
                        doc.reference.update("status", cancelledStatus)
                    }
                }

                fun finishCancelUi() {
                    setBookingLoading(false)
                    bookedRoomNames.remove(normalizeRoomKey(roomName))
                    myBookedRoomNames.remove(normalizeRoomKey(roomName))

                    if (ownerId.isNotBlank() && ownerId != currentUser.uid) {
                        NotificationInboxStore.sendNotification(
                            db = db,
                            recipientId = ownerId,
                            type = "BOOKING_CANCELLED",
                            title = getString(R.string.booking_notif_title_format, kosName, roomName),
                            message = getString(R.string.booking_msg_cancelled, roomName),
                            kosName = kosName,
                            dedupKey = "booking_cancel_${docId}_${normalizeRoomKey(roomName)}_${System.currentTimeMillis()}"
                        )
                    }

                    Toast.makeText(
                        this,
                        getString(R.string.booking_msg_cancelled, roomName),
                        Toast.LENGTH_LONG
                    ).show()

                    val targetIdx = roomList.indexOfFirst { it.roomName.equals(roomName, ignoreCase = true) }
                        .coerceAtLeast(0)
                    renderRoomCards()
                    selectRoomIndex(targetIdx)
                }

                if (releaseRoomTask != null) {
                    releaseRoomTask
                        .addOnSuccessListener { finishCancelUi() }
                        .addOnFailureListener {
                            setBookingLoading(false)
                            Toast.makeText(this, getString(R.string.booking_err_cancel_failed), Toast.LENGTH_SHORT).show()
                        }
                } else {
                    finishCancelUi()
                }
            }
            .addOnFailureListener {
                setBookingLoading(false)
                Toast.makeText(this, getString(R.string.booking_err_cancel_failed), Toast.LENGTH_SHORT).show()
            }
    }

    private fun showRoomEditorDialog(editIndex: Int?) {
        if (!isOwner) return
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val existingRoom = editIndex?.let { roomList.getOrNull(it) }
        val nextLetter = ('A' + roomList.size).toString()
        val defaultRoomLabel = getString(R.string.booking_room_prefix_format, nextLetter)

        dialogTempImageData = existingRoom?.roomImageUrl ?: ""

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val etName = EditText(this).apply {
            hint = getString(R.string.hint_kos_name)
            setText(existingRoom?.roomName ?: defaultRoomLabel)
        }
        val etPrice = EditText(this).apply {
            hint = getString(R.string.hint_price_month)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((existingRoom?.roomPrice ?: fallbackPrice).toString())
        }
        val etFac = EditText(this).apply {
            hint = getString(R.string.hint_facilities)
            setText(existingRoom?.roomFacilities ?: getString(R.string.hint_facilities))
        }

        val ivPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.bg_building_welcome)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (130 * density).toInt()
            ).apply { topMargin = (10 * density).toInt() }
        }
        if (dialogTempImageData.isNotEmpty()) {
            Glide.with(this).load(dialogTempImageData).into(ivPreview)
        }
        dialogPreviewImageView = ivPreview

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }
        val btnGal = AppCompatButton(this).apply {
            text = getString(R.string.btn_choose_gallery)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { pickRoomDialogGallery.launch("image/*") }
        }
        val btnCam = AppCompatButton(this).apply {
            text = getString(R.string.btn_take_camera)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { takeRoomDialogCamera.launch(null) }
        }
        btnRow.addView(btnGal)
        btnRow.addView(btnCam)

        layout.addView(etName)
        layout.addView(etPrice)
        layout.addView(etFac)
        layout.addView(ivPreview)
        layout.addView(btnRow)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (editIndex == null) getString(R.string.btn_add_kos) else getString(R.string.btn_edit_kos))
            .setView(layout)
            .setPositiveButton(getString(R.string.btn_save)) { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { defaultRoomLabel }
                val price = etPrice.text.toString().trim().toLongOrNull()?.takeIf { it > 0L } ?: fallbackPrice
                val fac = etFac.text.toString().trim().ifEmpty { getString(R.string.hint_facilities) }
                val updatedRoom = RoomTypeItem(name, price, fac, dialogTempImageData)

                if (editIndex == null) {
                    roomList.add(updatedRoom)
                    selectedIndex = roomList.lastIndex
                } else {
                    roomList[editIndex] = updatedRoom
                    selectedIndex = editIndex
                }
                saveRoomListToFirestore()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)

        if (editIndex != null && roomList.size > 1) {
            builder.setNeutralButton(getString(R.string.btn_confirm_delete)) { _, _ ->
                roomList.removeAt(editIndex)
                selectedIndex = 0
                saveRoomListToFirestore()
            }
        }

        builder.show()
    }

    private fun saveRoomListToFirestore() {
        if (!isOwner) {
            Toast.makeText(this, getString(R.string.err_not_owner_edit), Toast.LENGTH_SHORT).show()
            return
        }
        renderRoomCards()
        selectRoomIndex(selectedIndex)

        if (docId.isEmpty()) return

        if (!isNetworkConnected()) {
            showBookingState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isEmptyState = false,
                onRetry = { saveRoomListToFirestore() }
            )
            return
        }

        hideBookingStateCard()
        setBookingLoading(true, getString(R.string.loading_default))

        val mapped = roomList.map {
            hashMapOf(
                "roomName" to it.roomName,
                "roomPrice" to it.roomPrice,
                "roomFacilities" to it.roomFacilities,
                "roomImageUrl" to it.roomImageUrl
            )
        }

        startNetworkTimeout {
            showBookingState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_timeout_detail),
                isEmptyState = false,
                onRetry = { saveRoomListToFirestore() }
            )
        }

        db.collection("kos_listings").document(docId)
            .update("roomTypes", mapped)
            .addOnSuccessListener {
                if (isRequestCompleted) return@addOnSuccessListener
                cancelNetworkTimeout()
                setBookingLoading(false)
                Toast.makeText(this, getString(R.string.msg_record_updated), Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener {
                if (isRequestCompleted) return@addOnFailureListener
                showBookingState(
                    title = getString(R.string.err_network_title),
                    detail = getString(R.string.err_network_offline_detail),
                    isEmptyState = false,
                    onRetry = { saveRoomListToFirestore() }
                )
            }
    }

    private fun selectDuration(months: Int) {
        selectedMonths = months
        val buttons = listOf(
            1 to binding.btnDur1,
            3 to binding.btnDur3,
            6 to binding.btnDur6
        )
        for ((m, btn) in buttons) {
            if (m == months) {
                btn.setBackgroundResource(R.drawable.bg_btn_terracotta)
                btn.setTextColor(ContextCompat.getColor(this, R.color.banner_red))
            } else {
                btn.setBackgroundResource(R.drawable.bg_card_white)
                btn.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
        }
        updateTotalDisplay()
    }

    private fun updateTotalDisplay() {
        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }
        val currentRoom = roomList.getOrNull(selectedIndex) ?: return
        val total = currentRoom.roomPrice * selectedMonths
        binding.tvTotalPayment.text = rupiah.format(total)
    }

    private fun showPaymentConfirmationDialog() {
        val currentRoom = roomList.getOrNull(selectedIndex)
        if (currentRoom == null || isRoomBooked(currentRoom.roomName)) {
            Toast.makeText(this, getString(R.string.room_err_already_booked_select_other), Toast.LENGTH_SHORT).show()
            selectRoomIndex(firstAvailableRoomIndex())
            return
        }

        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }
        val total = currentRoom.roomPrice * selectedMonths
        val formattedTotal = rupiah.format(total)

        val sheetDialog = BottomSheetDialog(this)
        val sheetBinding = DialogPaymentBookingBinding.inflate(layoutInflater)
        sheetDialog.setContentView(sheetBinding.root)

        sheetBinding.tvPaySubtitle.text = getString(
            R.string.booking_sheet_subtitle_format,
            kosName,
            currentRoom.roomName,
            selectedMonths
        )
        sheetBinding.tvPayTotalHero.text = formattedTotal
        sheetBinding.tvPayDurationBadge.text = selectedMonths.toString()
        sheetBinding.btnSubmitPaySheet.text = getString(
            R.string.booking_sheet_submit_format,
            getString(R.string.btn_save),
            formattedTotal
        )

        var selectedMethod = getString(R.string.payment_bank)

        fun selectMethodCard(index: Int) {
            val cards = listOf(sheetBinding.cardPayBank, sheetBinding.cardPayWallet, sheetBinding.cardPayCash)
            val checks = listOf(sheetBinding.ivCheckPayBank, sheetBinding.ivCheckPayWallet, sheetBinding.ivCheckPayCash)
            cards.forEachIndexed { idx, card ->
                card.setBackgroundResource(if (idx == index) R.drawable.bg_btn_terracotta else R.drawable.bg_card_white)
                checks[idx].visibility = if (idx == index) View.VISIBLE else View.INVISIBLE
            }
            selectedMethod = when (index) {
                0 -> getString(R.string.payment_bank)
                1 -> getString(R.string.payment_ewallet)
                else -> getString(R.string.payment_cash)
            }
        }

        selectMethodCard(0)

        sheetBinding.cardPayBank.setOnClickListener { selectMethodCard(0) }
        sheetBinding.cardPayWallet.setOnClickListener { selectMethodCard(1) }
        sheetBinding.cardPayCash.setOnClickListener { selectMethodCard(2) }
        sheetBinding.btnClosePaySheet.setOnClickListener { sheetDialog.dismiss() }

        sheetBinding.btnSubmitPaySheet.setOnClickListener {
            sheetDialog.dismiss()
            submitBookingToFirestore(currentRoom, selectedMethod, total)
        }

        sheetDialog.show()
    }

    private fun submitBookingToFirestore(room: RoomTypeItem, paymentMethod: String, totalAmount: Long) {
        val user = auth.currentUser
        if (user == null) {
            showBookingState(
                title = getString(R.string.msg_session_expired),
                detail = getString(R.string.msg_session_expired_desc),
                isEmptyState = false,
                onRetry = { submitBookingToFirestore(room, paymentMethod, totalAmount) }
            )
            return
        }

        if (!isNetworkConnected()) {
            showBookingState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isEmptyState = false,
                onRetry = { submitBookingToFirestore(room, paymentMethod, totalAmount) }
            )
            return
        }

        if (isRoomBooked(room.roomName)) {
            Toast.makeText(this, getString(R.string.room_err_just_booked, room.roomName), Toast.LENGTH_SHORT).show()
            selectRoomIndex(firstAvailableRoomIndex())
            return
        }

        hideBookingStateCard()
        setBookingLoading(true, getString(R.string.loading_default))

        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }
        val formattedAmount = rupiah.format(totalAmount)

        val bookerLabel = user.displayName?.takeIf { it.isNotBlank() }
            ?: user.email?.substringBefore("@")
            ?: getString(R.string.app_name)

        val recordData = hashMapOf(
            "userId" to user.uid,
            "ownerId" to ownerId,
            "kosDocId" to docId,
            "roomName" to room.roomName,
            "bookerName" to bookerLabel,
            "bookerEmail" to (user.email ?: ""),
            "kosName" to kosName,
            "recordType" to getString(R.string.booking_record_type_rent),
            "title" to getString(R.string.booking_record_title_format, room.roomName, selectedMonths, paymentMethod),
            "amount" to totalAmount,
            "dueDate" to getString(R.string.booking_due_meta_format, selectedMonths, bookerLabel),
            "status" to getString(R.string.booking_status_waiting),
            "createdAt" to System.currentTimeMillis()
        )

        startNetworkTimeout {
            showBookingState(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_timeout_detail),
                isEmptyState = false,
                onRetry = { submitBookingToFirestore(room, paymentMethod, totalAmount) }
            )
        }

        db.collection("kos_daily_records").add(recordData)
            .addOnSuccessListener { docRef ->
                if (isRequestCompleted) return@addOnSuccessListener

                if (docId.isNotBlank()) {
                    db.collection("kos_listings").document(docId)
                        .update("bookedRooms", FieldValue.arrayUnion(room.roomName))
                }

                cancelNetworkTimeout()
                setBookingLoading(false)
                if (ownerId.isNotBlank() && ownerId != user.uid) {
                    NotificationInboxStore.sendNotification(
                        db = db,
                        recipientId = ownerId,
                        type = "BOOKING_NEW",
                        title = getString(R.string.booking_notif_title_format, kosName, room.roomName),
                        message = getString(R.string.booking_notif_msg_format, bookerLabel, formattedAmount),
                        kosName = kosName,
                        dedupKey = "booking_new_${docRef.id}"
                    )
                }
                Toast.makeText(
                    this,
                    getString(R.string.msg_record_saved),
                    Toast.LENGTH_LONG
                ).show()
                val intent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("OPEN_TAB", R.id.nav_bill)
                }
                startActivity(intent)
                finish()
            }
            .addOnFailureListener {
                if (isRequestCompleted) return@addOnFailureListener
                showBookingState(
                    title = getString(R.string.err_network_title),
                    detail = getString(R.string.err_network_offline_detail),
                    isEmptyState = false,
                    onRetry = { submitBookingToFirestore(room, paymentMethod, totalAmount) }
                )
            }
    }

    override fun onDestroy() {
        kosRoomListener?.remove()
        dailyBookingListener?.remove()
        cancelNetworkTimeout()
        super.onDestroy()
    }
}