package com.juliana.koskita

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.juliana.koskita.databinding.ActivityDetailKosBinding
import java.text.NumberFormat
import java.util.Locale

class DetailKosActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailKosBinding
    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private var docId: String = ""
    private var currentItem: KosItem? = null
    private var ownerPhoneNumber: String = ""
    private var isDescExpanded = false

    private var loadingOverlay: LinearLayout? = null
    private var stateBanner: LinearLayout? = null
    private var tvStateTitle: TextView? = null
    private var tvStateDesc: TextView? = null
    private var btnStateRetry: AppCompatButton? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    private fun isCurrentUserOwner(item: KosItem?): Boolean {
        val currentUid = auth.currentUser?.uid.orEmpty()
        if (currentUid.isEmpty() || item == null) return false
        val kosOwnerId = item.ownerId.trim()
        return kosOwnerId == currentUid || kosOwnerId.isEmpty()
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
        binding = ActivityDetailKosBinding.inflate(layoutInflater)
        setContentView(binding.root)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()
        docId = intent.getStringExtra("DOC_ID") ?: ""

        setupStateViews()
        binding.layoutOwnerActions.visibility = View.GONE

        binding.btnBackDetail.setOnClickListener { finish() }

        binding.btnFavoriteDetail.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            val uid = auth.currentUser?.uid
            if (uid.isNullOrBlank()) {
                Toast.makeText(this, getString(R.string.msg_login_required), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!isNetworkConnected()) {
                Toast.makeText(this, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (item.id.isBlank()) return@setOnClickListener

            val isFav = item.favoriteUserIds.contains(uid)
            val op = if (isFav) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
            db.collection("kos_listings").document(item.id)
                .update("favoriteUserIds", op)
                .addOnSuccessListener { loadDetailData(showLoading = false) }
                .addOnFailureListener {
                    Toast.makeText(this, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                }
        }

        binding.tvReadMoreDesc.setOnClickListener {
            isDescExpanded = !isDescExpanded
            binding.tvDetailDesc.maxLines = if (isDescExpanded) 20 else 3
            binding.tvReadMoreDesc.text = if (isDescExpanded) {
                getString(R.string.read_less_desc)
            } else {
                getString(R.string.read_more_desc)
            }
        }

        binding.btnCheckLocationMap.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            openLocationInMap(item)
        }

        binding.tvDetailDistance.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            openLocationInMap(item)
        }

        binding.btnChatOwner.setOnClickListener {
            showOwnerPhoneOnly()
        }

        binding.btnBookDetail.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            val roomsToSend = if (item.roomTypes.isNotEmpty()) {
                ArrayList(item.roomTypes)
            } else {
                arrayListOf(
                    RoomTypeItem(item.roomTypeAName, item.roomTypeAPrice, item.facilities, item.imageUrl),
                    RoomTypeItem(item.roomTypeBName, item.roomTypeBPrice, item.facilities, item.imageUrl)
                )
            }
            val bookIntent = Intent(this, BookingKosActivity::class.java).apply {
                putExtra("DOC_ID", item.id)
                putExtra("OWNER_ID", item.ownerId)
                putExtra("KOS_NAME", item.kosName)
                putExtra("DISTANCE", item.distanceText)
                putExtra("RATING", item.rating)
                putExtra("PRICE", item.pricePerMonth)
                putExtra("IMAGE_URL", item.imageUrl)
                putExtra("ROOM_TYPES", roomsToSend)
            }
            startActivity(bookIntent)
        }

        binding.btnEditDetail.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            if (!isCurrentUserOwner(item)) {
                Toast.makeText(this, getString(R.string.err_detail_not_owner_edit), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val editIntent = Intent(this, FormKosActivity::class.java).apply {
                putExtra("DOC_ID", item.id)
                putExtra("OWNER_ID", item.ownerId)
                putExtra("OWNER_NAME", item.ownerName)
                putExtra("OWNER_PHONE", ownerPhoneNumber)
                putExtra("KOS_NAME", item.kosName)
                putExtra("KOS_TYPE", item.kosType)
                putExtra("DISTANCE", item.distanceText)
                putExtra("RATING", item.rating)
                putExtra("REVIEWS", item.reviewCount)
                putExtra("PRICE", item.pricePerMonth)
                putExtra("ROOM_A_NAME", item.roomTypeAName)
                putExtra("ROOM_A_PRICE", item.roomTypeAPrice)
                putExtra("ROOM_B_NAME", item.roomTypeBName)
                putExtra("ROOM_B_PRICE", item.roomTypeBPrice)
                putExtra("ROOM_TYPES", ArrayList(item.roomTypes))
                putExtra("ADDRESS", item.address)
                putExtra("FACILITIES", item.facilities)
                putExtra("DESC", item.description)
                putExtra("IMAGE_URL", item.imageUrl)
                putStringArrayListExtra("FAVORITES", ArrayList(item.favoriteUserIds))
                putExtra("CREATED_AT", item.createdAt)
            }
            startActivity(editIntent)
        }

        binding.btnDeleteDetail.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            if (!isCurrentUserOwner(item)) {
                Toast.makeText(this, getString(R.string.err_detail_not_owner_delete), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            AlertDialog.Builder(this)
                .setTitle(getString(R.string.dialog_delete_kos_title))
                .setMessage(getString(R.string.dialog_delete_kos_msg, item.kosName))
                .setPositiveButton(getString(R.string.btn_confirm_delete)) { _, _ ->
                    if (!isNetworkConnected()) {
                        Toast.makeText(this, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    if (docId.isNotEmpty() && isCurrentUserOwner(currentItem)) {
                        db.collection("kos_listings").document(docId).delete()
                            .addOnSuccessListener {
                                Toast.makeText(this, getString(R.string.msg_kos_deleted), Toast.LENGTH_SHORT).show()
                                finish()
                            }
                            .addOnFailureListener {
                                Toast.makeText(this, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                            }
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }
    }

    private fun setupStateViews() {
        val rootGroup = binding.root as? ViewGroup ?: return
        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)

        if (loadingOverlay == null) {
            val overlay = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(if (isNight) Color.parseColor("#181312") else Color.parseColor("#FAF4F0"))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                visibility = View.GONE
                isClickable = true
                isFocusable = true
            }

            val pb = ProgressBar(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (38 * density).toInt(),
                    (38 * density).toInt()
                )
            }

            val tvLoad = TextView(this).apply {
                text = getString(R.string.loading_detail_kos)
                textSize = 13f
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (10 * density).toInt() }
            }

            overlay.addView(pb)
            overlay.addView(tvLoad)
            rootGroup.addView(overlay)
            loadingOverlay = overlay
        }

        if (stateBanner == null) {
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14 * density
                    setColor(if (isNight) Color.parseColor("#2B1C1B") else Color.parseColor("#FDECEC"))
                    setStroke((1 * density).toInt(), Color.parseColor("#E5A9A9"))
                }
                val pad = (18 * density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                visibility = View.GONE
            }

            val titleTv = TextView(this).apply {
                textSize = 15f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.parseColor("#C62828"))
                gravity = Gravity.CENTER
            }

            val descTv = TextView(this).apply {
                textSize = 12.5f
                setTextColor(if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#5E524E"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }

            val retryBtn = AppCompatButton(this).apply {
                text = getString(R.string.btn_retry)
                isAllCaps = false
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.bg_btn_terracotta)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (40 * density).toInt()
                ).apply {
                    topMargin = (12 * density).toInt()
                    val hPad = (22 * density).toInt()
                    setPadding(hPad, 0, hPad, 0)
                }
                setOnClickListener {
                    loadDetailData(showLoading = true)
                }
            }

            banner.addView(titleTv)
            banner.addView(descTv)
            banner.addView(retryBtn)

            val targetParent = (binding.tvDetailTitle.parent as? ViewGroup) ?: rootGroup
            val idx = targetParent.indexOfChild(binding.tvDetailTitle).coerceAtLeast(0)
            targetParent.addView(banner, idx)

            stateBanner = banner
            tvStateTitle = titleTv
            tvStateDesc = descTv
            btnStateRetry = retryBtn
        }
    }

    private fun showDetailLoading(show: Boolean) {
        loadingOverlay?.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            stateBanner?.visibility = View.GONE
        }
    }

    private fun showDetailStateMessage(
        title: String,
        message: String,
        isError: Boolean,
        showRetry: Boolean = true,
        notifyToast: Boolean = false
    ) {
        cancelNetworkTimeout()
        loadingOverlay?.visibility = View.GONE
        val isNight = ThemeManager.isDarkMode(this)
        val density = resources.displayMetrics.density

        (stateBanner?.background as? GradientDrawable)?.apply {
            if (isError) {
                setColor(if (isNight) Color.parseColor("#2B1C1B") else Color.parseColor("#FDECEC"))
                setStroke((1 * density).toInt(), Color.parseColor("#E5A9A9"))
            } else {
                setColor(if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF"))
                setStroke(
                    (1 * density).toInt(),
                    if (isNight) Color.parseColor("#4A3B36") else Color.parseColor("#E5D8D0")
                )
            }
        }

        tvStateTitle?.text = title
        tvStateTitle?.setTextColor(
            if (isError) Color.parseColor("#C62828")
            else ContextCompat.getColor(this, R.color.text_primary)
        )
        tvStateDesc?.text = message
        btnStateRetry?.visibility = if (showRetry) View.VISIBLE else View.GONE
        stateBanner?.visibility = View.VISIBLE
        binding.layoutOwnerActions.visibility = View.GONE

        if (notifyToast) {
            Toast.makeText(this, title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideDetailStateMessage() {
        cancelNetworkTimeout()
        loadingOverlay?.visibility = View.GONE
        stateBanner?.visibility = View.GONE
    }

    private fun showOwnerPhoneOnly() {
        val rawPhone = ownerPhoneNumber.trim()
        if (rawPhone.isEmpty()) {
            Toast.makeText(this, getString(R.string.msg_owner_phone_missing), Toast.LENGTH_SHORT).show()
            return
        }

        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.dialog_owner_phone_title), rawPhone))

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_owner_phone_title))
            .setMessage(getString(R.string.dialog_owner_phone_msg, rawPhone))
            .setPositiveButton(getString(R.string.btn_close), null)
            .show()
    }

    private fun openLocationInMap(item: KosItem) {
        val searchQuery = listOf(item.kosName, item.address, item.distanceText)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
            .ifEmpty { getString(R.string.title_detail_kos) }

        val encoded = Uri.encode(searchQuery)

        val latProp = runCatching {
            item::class.java.getMethod("getLatitude").invoke(item) as? Double
        }.getOrNull()
        val lngProp = runCatching {
            item::class.java.getMethod("getLongitude").invoke(item) as? Double
        }.getOrNull()

        val geoUri = if (latProp != null && lngProp != null && latProp != 0.0 && lngProp != 0.0) {
            Uri.parse("geo:$latProp,$lngProp?q=$latProp,$lngProp($encoded)")
        } else {
            Uri.parse("geo:0,0?q=$encoded")
        }

        val mapIntent = Intent(Intent.ACTION_VIEW, geoUri)
        try {
            startActivity(mapIntent)
        } catch (_: ActivityNotFoundException) {
            try {
                val webUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadDetailData(showLoading = currentItem == null)
    }

    override fun onDestroy() {
        cancelNetworkTimeout()
        super.onDestroy()
    }

    private fun loadDetailData(showLoading: Boolean = true) {
        if (docId.isBlank()) {
            showDetailStateMessage(
                title = getString(R.string.err_detail_missing_title),
                message = getString(R.string.err_detail_missing_desc),
                isError = false,
                showRetry = false
            )
            return
        }

        if (!isNetworkConnected() && currentItem == null) {
            showDetailStateMessage(
                title = getString(R.string.err_network_title),
                message = getString(R.string.err_network_offline_detail),
                isError = true,
                showRetry = true,
                notifyToast = true
            )
            return
        }

        if (showLoading) {
            showDetailLoading(true)
        }

        if (currentItem == null) {
            startNetworkTimeout {
                if (currentItem == null) {
                    showDetailStateMessage(
                        title = getString(R.string.err_network_title),
                        message = getString(R.string.err_network_timeout_detail),
                        isError = true,
                        showRetry = true,
                        notifyToast = true
                    )
                } else {
                    loadingOverlay?.visibility = View.GONE
                }
            }
        }

        db.collection("kos_listings").document(docId).get()
            .addOnSuccessListener { doc ->
                cancelNetworkTimeout()
                loadingOverlay?.visibility = View.GONE
                if (!doc.exists()) {
                    currentItem = null
                    showDetailStateMessage(
                        title = getString(R.string.err_detail_unavailable_title),
                        message = getString(R.string.err_detail_unavailable_desc),
                        isError = false,
                        showRetry = true
                    )
                    return@addOnSuccessListener
                }

                val item = doc.toObject(KosItem::class.java)?.copy(id = doc.id)
                if (item == null) {
                    showDetailStateMessage(
                        title = getString(R.string.err_detail_format_title),
                        message = getString(R.string.err_detail_format_desc),
                        isError = false,
                        showRetry = true
                    )
                    return@addOnSuccessListener
                }

                hideDetailStateMessage()
                currentItem = item
                ownerPhoneNumber = doc.getString("ownerPhone").orEmpty()

                val currentUid = auth.currentUser?.uid ?: ""
                val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                    maximumFractionDigits = 0
                }

                binding.tvDetailCategory.text = item.kosType
                binding.tvDetailRating.text = getString(R.string.detail_rating_format, item.rating.toString(), item.reviewCount)
                binding.tvDetailTitle.text = item.kosName
                binding.tvDetailPrice.text = rupiah.format(item.pricePerMonth)
                binding.tvDetailDistance.text = item.distanceText.ifBlank { getString(R.string.detail_check_map_hint) }
                binding.tvDetailAddress.text = getString(R.string.detail_address_prefix, item.address)
                binding.tvDetailDesc.text = item.description.ifEmpty {
                    getString(R.string.detail_default_desc, item.facilities)
                }

                renderFacilities(item.facilities)

                val isFav = item.favoriteUserIds.contains(currentUid)
                binding.btnFavoriteDetail.setImageResource(
                    if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off
                )
                binding.btnFavoriteDetail.setColorFilter(
                    ContextCompat.getColor(
                        this,
                        if (isFav) R.color.heart_red else R.color.text_primary
                    )
                )

                binding.layoutOwnerActions.visibility =
                    if (isCurrentUserOwner(item)) View.VISIBLE else View.GONE

                if (item.imageUrl.isNotEmpty()) {
                    Glide.with(this)
                        .load(item.imageUrl)
                        .placeholder(R.drawable.bg_building_welcome)
                        .error(R.drawable.bg_building_welcome)
                        .into(binding.ivDetailPhoto)
                } else {
                    binding.ivDetailPhoto.setImageResource(R.drawable.bg_building_welcome)
                }
            }
            .addOnFailureListener {
                cancelNetworkTimeout()
                if (currentItem == null) {
                    showDetailStateMessage(
                        title = getString(R.string.err_network_title),
                        message = getString(R.string.err_network_offline_detail),
                        isError = true,
                        showRetry = true,
                        notifyToast = true
                    )
                } else {
                    loadingOverlay?.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                }
            }
    }

    private fun renderFacilities(facilitiesRaw: String) {
        val container = binding.layoutFacilitiesContainer
        container.removeAllViews()

        val fallbackFacilities = getString(R.string.detail_fallback_facilities)
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val list = facilitiesRaw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { fallbackFacilities }

        val density = resources.displayMetrics.density
        val boxWidth = (74 * density).toInt()
        val boxHeight = (72 * density).toInt()
        val marginEnd = (8 * density).toInt()
        val iconSize = (22 * density).toInt()

        val kwAc = getString(R.string.facility_kw_ac)
        val kwFan = getString(R.string.facility_kw_fan)
        val kwWifi = getString(R.string.facility_kw_wifi)
        val kwWifiAlt = getString(R.string.facility_kw_wifi_alt)
        val kwInternet = getString(R.string.facility_kw_internet)
        val kwBath = getString(R.string.facility_kw_bath)
        val kwBathAlt = getString(R.string.facility_kw_bath_alt)
        val kwParking = getString(R.string.facility_kw_parking)
        val kwMotorbike = getString(R.string.facility_kw_motorbike)
        val kwKitchen = getString(R.string.facility_kw_kitchen)
        val kwCook = getString(R.string.facility_kw_cook)

        for (facility in list) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(ContextCompat.getColor(this@DetailKosActivity, R.color.bg_card))
                setPadding(10, 8, 10, 8)
                layoutParams = LinearLayout.LayoutParams(boxWidth, boxHeight).apply {
                    this.marginEnd = marginEnd
                }
            }

            val iconRes = when {
                facility.contains(kwAc, true) || facility.contains(kwFan, true) ->
                    android.R.drawable.ic_menu_compass
                facility.contains(kwWifi, true) || facility.contains(kwWifiAlt, true) || facility.contains(kwInternet, true) ->
                    android.R.drawable.ic_menu_share
                facility.contains(kwBath, true) || facility.contains(kwBathAlt, true) ->
                    android.R.drawable.ic_menu_myplaces
                facility.contains(kwParking, true) || facility.contains(kwMotorbike, true) ->
                    android.R.drawable.ic_dialog_map
                facility.contains(kwKitchen, true) || facility.contains(kwCook, true) ->
                    android.R.drawable.ic_menu_agenda
                else -> android.R.drawable.btn_star_big_on
            }

            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(ContextCompat.getColor(this@DetailKosActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }

            val tv = TextView(this).apply {
                text = facility
                textSize = 10f
                maxLines = 2
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@DetailKosActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (4 * density).toInt()
                }
            }

            box.addView(iv)
            box.addView(tv)
            container.addView(box)
        }
    }
}