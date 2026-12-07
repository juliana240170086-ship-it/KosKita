package com.juliana.koskita

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.juliana.koskita.databinding.ActivityFormKosBinding
import java.io.ByteArrayOutputStream
import java.util.Locale

class FormKosActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFormKosBinding
    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore

    private var editDocId: String? = null
    private var existingOwnerId: String = ""
    private var existingOwnerName: String = ""
    private var existingRating: Double = 4.8
    private var existingReviews: Int = 25
    private var existingFavorites: ArrayList<String> = arrayListOf()
    private var existingCreatedAt: Long = System.currentTimeMillis()
    private var existingRoomTypes: ArrayList<RoomTypeItem> = arrayListOf()
    private var currentImageData: String = ""

    private var currentLat: Double? = null
    private var currentLng: Double? = null

    private var tvFormStatusLabel: TextView? = null
    private var formStateCard: LinearLayout? = null
    private var tvFormStateTitle: TextView? = null
    private var tvFormStateDesc: TextView? = null
    private var btnFormRetry: AppCompatButton? = null
    private var retryAction: (() -> Unit)? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    private val kosTypes by lazy {
        listOf(
            getString(R.string.kos_type_putri),
            getString(R.string.kos_type_putra),
            getString(R.string.kos_type_eksklusif)
        )
    }

    private fun openGalleryPicker() {
        pickGalleryLauncher.launch("image/*")
    }

    private fun openCameraPicker() {
        takeCameraLauncher.launch(null)
    }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                    permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (granted) {
                fetchCurrentLocationAndOpenMap()
            } else {
                Toast.makeText(this, getString(R.string.msg_location_denied), Toast.LENGTH_LONG).show()
                openMapPreview()
            }
        }

    private val pickGalleryLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let {
                try {
                    val inputStream = contentResolver.openInputStream(it)
                    val originalBitmap = BitmapFactory.decodeStream(inputStream)
                    inputStream?.close()

                    if (originalBitmap != null) {
                        val resized = resizeBitmap(originalBitmap, 720)
                        binding.ivPreviewForm.setImageBitmap(resized)
                        currentImageData = bitmapToBase64DataUrl(resized)
                        hideFormStateCard()
                    } else {
                        showFormError(
                            title = getString(R.string.err_form_gallery_empty_title),
                            detail = getString(R.string.err_form_gallery_empty_desc),
                            isEmptyState = true,
                            onRetry = { openGalleryPicker() }
                        )
                    }
                } catch (_: Exception) {
                    showFormError(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_form_gallery_fail),
                        isEmptyState = false,
                        onRetry = { openGalleryPicker() }
                    )
                }
            }
        }

    private val takeCameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
            bitmap?.let {
                val resized = resizeBitmap(it, 720)
                binding.ivPreviewForm.setImageBitmap(resized)
                currentImageData = bitmapToBase64DataUrl(resized)
                hideFormStateCard()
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
        bitmap.compress(Bitmap.CompressFormat.JPEG, 65, stream)
        val base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        return getString(R.string.form_data_url_jpeg_prefix) + base64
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
        binding = ActivityFormKosBinding.inflate(layoutInflater)
        setContentView(binding.root)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        existingRating = getString(R.string.form_default_rating).toDoubleOrNull() ?: 4.8
        existingReviews = getString(R.string.form_default_review_count).toIntOrNull() ?: 25

        val typeAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, kosTypes)
        binding.spinnerKosType.adapter = typeAdapter

        setupFormStateViews()
        checkIntentData()

        binding.tilDistance.setEndIconOnClickListener {
            requestCurrentLocationOrMap()
        }

        binding.btnBackForm.setOnClickListener { finish() }
        binding.btnPickGallery.setOnClickListener { openGalleryPicker() }
        binding.btnTakeCamera.setOnClickListener { openCameraPicker() }
        binding.btnSubmitForm.setOnClickListener { validateAndSave() }
    }

    private fun setupFormStateViews() {
        val density = resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(this)
        val parentGroup = binding.btnSubmitForm.parent as? ViewGroup ?: return
        val submitIdx = parentGroup.indexOfChild(binding.btnSubmitForm).coerceAtLeast(0)

        if (tvFormStatusLabel == null) {
            val statusTv = TextView(this).apply {
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (6 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
            }
            val pbIdx = parentGroup.indexOfChild(binding.progressForm)
            if (pbIdx >= 0) {
                parentGroup.addView(statusTv, pbIdx + 1)
            } else {
                parentGroup.addView(statusTv, submitIdx)
            }
            tvFormStatusLabel = statusTv
        }

        if (formStateCard == null) {
            val card = LinearLayout(this).apply {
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
                    bottomMargin = (12 * density).toInt()
                }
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
                    retryAction?.invoke()
                }
            }

            card.addView(titleTv)
            card.addView(descTv)
            card.addView(retryBtn)

            parentGroup.addView(card, submitIdx)
            formStateCard = card
            tvFormStateTitle = titleTv
            tvFormStateDesc = descTv
            btnFormRetry = retryBtn
        }
    }

    private fun hideFormStateCard() {
        formStateCard?.visibility = View.GONE
        retryAction = null
    }

    private fun showFormError(
        title: String,
        detail: String,
        isEmptyState: Boolean = false,
        onRetry: (() -> Unit)? = null
    ) {
        cancelNetworkTimeout()
        setLoading(false)
        retryAction = onRetry
        val isNight = ThemeManager.isDarkMode(this)
        val density = resources.displayMetrics.density

        (formStateCard?.background as? GradientDrawable)?.apply {
            if (isEmptyState) {
                setColor(if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF"))
                setStroke(
                    (1 * density).toInt(),
                    if (isNight) Color.parseColor("#4A3B36") else Color.parseColor("#E5D8D0")
                )
            } else {
                setColor(if (isNight) Color.parseColor("#2B1C1B") else Color.parseColor("#FDECEC"))
                setStroke((1 * density).toInt(), Color.parseColor("#E5A9A9"))
            }
        }

        tvFormStateTitle?.text = title
        tvFormStateTitle?.setTextColor(
            if (isEmptyState) ContextCompat.getColor(this, R.color.text_primary)
            else Color.parseColor("#C62828")
        )
        tvFormStateDesc?.text = detail
        btnFormRetry?.visibility = if (onRetry != null) View.VISIBLE else View.GONE
        formStateCard?.visibility = View.VISIBLE
        if (!isEmptyState) {
            Toast.makeText(this, title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestCurrentLocationOrMap() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted || coarseGranted) {
            fetchCurrentLocationAndOpenMap()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    @Suppress("MissingPermission")
    private fun fetchCurrentLocationAndOpenMap() {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = locationManager.getProviders(true)
        var bestLocation: Location? = null

        for (provider in providers) {
            val loc = locationManager.getLastKnownLocation(provider) ?: continue
            if (bestLocation == null || loc.accuracy < bestLocation.accuracy) {
                bestLocation = loc
            }
        }

        if (bestLocation != null) {
            currentLat = bestLocation.latitude
            currentLng = bestLocation.longitude

            val addressLine = resolveAddressName(bestLocation.latitude, bestLocation.longitude)
            if (!addressLine.isNullOrBlank()) {
                if (binding.etAddress.text.isNullOrBlank()) {
                    binding.etAddress.setText(addressLine)
                }
                if (binding.etDistance.text.isNullOrBlank()) {
                    binding.etDistance.setText(addressLine)
                }
            } else if (binding.etDistance.text.isNullOrBlank()) {
                binding.etDistance.setText(
                    getString(
                        R.string.form_coord_lat_lng_format,
                        bestLocation.latitude,
                        bestLocation.longitude
                    )
                )
            }

            openMapWithCoordinates(bestLocation.latitude, bestLocation.longitude, addressLine)
        } else {
            Toast.makeText(this, getString(R.string.msg_gps_unavailable), Toast.LENGTH_LONG).show()
            openMapPreview()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveAddressName(lat: Double, lng: Double): String? {
        return try {
            val geocoder = Geocoder(this, Locale("id", "ID"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val results = geocoder.getFromLocation(lat, lng, 1)
                results?.firstOrNull()?.getAddressLine(0)
            } else {
                geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()?.getAddressLine(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun openMapWithCoordinates(lat: Double, lng: Double, labelText: String?) {
        val label = Uri.encode(
            labelText?.takeIf { it.isNotBlank() }
                ?: binding.etKosName.text.toString().trim().ifEmpty { getString(R.string.title_detail_kos) }
        )
        val geoUri = Uri.parse("geo:$lat,$lng?q=$lat,$lng($label)")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: ActivityNotFoundException) {
            try {
                val webUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lng")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openMapPreview() {
        val query = listOf(
            binding.etKosName.text.toString().trim(),
            binding.etDistance.text.toString().trim(),
            binding.etAddress.text.toString().trim()
        ).filter { it.isNotEmpty() }.joinToString(", ")

        val encoded = Uri.encode(query)
        val geoUri = if (encoded.isNotEmpty()) {
            Uri.parse("geo:0,0?q=$encoded")
        } else {
            Uri.parse("geo:0,0")
        }

        try {
            startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: ActivityNotFoundException) {
            try {
                val webUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(this, getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun checkIntentData() {
        editDocId = intent.getStringExtra("DOC_ID")
        val targetDocId = editDocId
        if (!targetDocId.isNullOrEmpty()) {
            val currentUid = auth.currentUser?.uid.orEmpty()
            existingOwnerId = intent.getStringExtra("OWNER_ID") ?: ""

            if (currentUid.isEmpty() || existingOwnerId.isEmpty() || existingOwnerId != currentUid) {
                Toast.makeText(this, getString(R.string.err_form_not_owner), Toast.LENGTH_LONG).show()
                finish()
                return
            }

            binding.tvHeaderForm.text = getString(R.string.title_edit_kos)
            binding.btnSubmitForm.text = getString(R.string.btn_update_kos)

            existingOwnerName = intent.getStringExtra("OWNER_NAME") ?: ""
            existingRating = intent.getDoubleExtra(
                "RATING",
                getString(R.string.form_default_rating).toDoubleOrNull() ?: 4.8
            )
            existingReviews = intent.getIntExtra(
                "REVIEWS",
                getString(R.string.form_default_review_count).toIntOrNull() ?: 25
            )
            existingFavorites = intent.getStringArrayListExtra("FAVORITES") ?: arrayListOf()
            existingCreatedAt = intent.getLongExtra("CREATED_AT", System.currentTimeMillis())

            @Suppress("UNCHECKED_CAST")
            existingRoomTypes = (intent.getSerializableExtra("ROOM_TYPES") as? ArrayList<RoomTypeItem>) ?: arrayListOf()

            binding.etKosName.setText(intent.getStringExtra("KOS_NAME") ?: "")
            binding.etDistance.setText(intent.getStringExtra("DISTANCE") ?: "")

            val price = intent.getLongExtra("PRICE", 0L)
            if (price > 0L) binding.etPrice.setText(price.toString())

            binding.etAddress.setText(intent.getStringExtra("ADDRESS") ?: "")
            binding.etOwnerPhone.setText(intent.getStringExtra("OWNER_PHONE") ?: "")
            binding.etFacilities.setText(intent.getStringExtra("FACILITIES") ?: "")
            binding.etDescForm.setText(intent.getStringExtra("DESC") ?: "")

            val type = intent.getStringExtra("KOS_TYPE") ?: ""
            val idx = kosTypes.indexOf(type)
            if (idx >= 0) binding.spinnerKosType.setSelection(idx)

            currentImageData = intent.getStringExtra("IMAGE_URL") ?: ""
            if (currentImageData.isNotEmpty()) {
                Glide.with(this)
                    .load(currentImageData)
                    .placeholder(R.drawable.bg_building_welcome)
                    .into(binding.ivPreviewForm)
            }

            fetchLatestEditKosData(targetDocId)
        }
    }

    private fun fetchLatestEditKosData(targetDocId: String) {
        if (!isNetworkConnected()) {
            showFormError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isEmptyState = false,
                onRetry = { fetchLatestEditKosData(targetDocId) }
            )
            return
        }

        setLoading(true, getString(R.string.loading_form_fetch))
        hideFormStateCard()

        startNetworkTimeout {
            showFormError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_timeout_detail),
                isEmptyState = false,
                onRetry = { fetchLatestEditKosData(targetDocId) }
            )
        }

        db.collection("kos_listings").document(targetDocId).get()
            .addOnSuccessListener { doc ->
                if (isRequestCompleted) return@addOnSuccessListener
                cancelNetworkTimeout()
                setLoading(false)
                if (!doc.exists()) {
                    showFormError(
                        title = getString(R.string.err_form_doc_missing_title),
                        detail = getString(R.string.err_form_doc_missing_desc),
                        isEmptyState = true,
                        onRetry = { fetchLatestEditKosData(targetDocId) }
                    )
                    return@addOnSuccessListener
                }

                val phone = doc.getString("ownerPhone").orEmpty()
                if (phone.isNotEmpty() && binding.etOwnerPhone.text.isNullOrEmpty()) {
                    binding.etOwnerPhone.setText(phone)
                }
                currentLat = doc.getDouble("latitude")
                currentLng = doc.getDouble("longitude")
            }
            .addOnFailureListener {
                if (isRequestCompleted) return@addOnFailureListener
                showFormError(
                    title = getString(R.string.err_network_title),
                    detail = getString(R.string.err_form_save_failed),
                    isEmptyState = false,
                    onRetry = { fetchLatestEditKosData(targetDocId) }
                )
            }
    }

    private fun validateAndSave() {
        val user = auth.currentUser
        if (user == null) {
            showFormError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.msg_login_required),
                isEmptyState = false,
                onRetry = { validateAndSave() }
            )
            return
        }

        val kosName = binding.etKosName.text.toString().trim()
        val mapLocation = binding.etDistance.text.toString().trim()
        val priceText = binding.etPrice.text.toString().trim()
        val address = binding.etAddress.text.toString().trim()
        val ownerPhoneRaw = binding.etOwnerPhone.text.toString().trim()
        val facilities = binding.etFacilities.text.toString().trim()
        val description = binding.etDescForm.text.toString().trim()

        binding.tilKosName.error = null
        binding.tilPrice.error = null
        binding.tilAddress.error = null
        binding.tilOwnerPhone.error = null

        if (kosName.isEmpty()) {
            binding.tilKosName.error = getString(R.string.err_form_kos_name)
            binding.etKosName.requestFocus()
            return
        }
        val price = priceText.toLongOrNull() ?: 0L
        if (price <= 0L) {
            binding.tilPrice.error = getString(R.string.err_form_price)
            binding.etPrice.requestFocus()
            return
        }
        if (address.isEmpty()) {
            binding.tilAddress.error = getString(R.string.err_form_address)
            binding.etAddress.requestFocus()
            return
        }

        val digitsOnlyPhone = ownerPhoneRaw.replace(Regex(getString(R.string.form_regex_digits_only)), "")
        if (digitsOnlyPhone.length < 9) {
            binding.tilOwnerPhone.error = getString(R.string.err_form_owner_phone)
            binding.etOwnerPhone.requestFocus()
            return
        }

        val docId = editDocId
        if (!docId.isNullOrEmpty() && (existingOwnerId.isEmpty() || existingOwnerId != user.uid)) {
            Toast.makeText(this, getString(R.string.err_form_not_owner_save), Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (!isNetworkConnected()) {
            showFormError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_form_save_offline),
                isEmptyState = false,
                onRetry = { validateAndSave() }
            )
            return
        }

        hideFormStateCard()

        val mappedRooms = existingRoomTypes.map {
            hashMapOf(
                "roomName" to it.roomName,
                "roomPrice" to it.roomPrice,
                "roomFacilities" to it.roomFacilities,
                "roomImageUrl" to it.roomImageUrl
            )
        }

        val kosType = binding.spinnerKosType.selectedItem.toString()
        val ownerId = if (docId.isNullOrEmpty()) user.uid else existingOwnerId
        val ownerName = existingOwnerName.ifEmpty { user.displayName ?: getString(R.string.app_name) }

        val isUpdate = !docId.isNullOrEmpty()
        setLoading(
            true,
            if (isUpdate) getString(R.string.loading_form_update) else getString(R.string.loading_form_create)
        )

        val dataMap = hashMapOf<String, Any>(
            "ownerId" to ownerId,
            "ownerName" to ownerName,
            "ownerPhone" to ownerPhoneRaw,
            "kosName" to kosName,
            "kosType" to kosType,
            "distanceText" to mapLocation.ifEmpty { address.ifEmpty { getString(R.string.detail_check_map_hint) } },
            "rating" to existingRating,
            "reviewCount" to existingReviews,
            "pricePerMonth" to price,
            "roomTypes" to mappedRooms,
            "address" to address,
            "facilities" to facilities,
            "description" to description,
            "imageUrl" to currentImageData,
            "favoriteUserIds" to existingFavorites,
            "createdAt" to existingCreatedAt
        )
        if (currentLat != null && currentLng != null) {
            dataMap["latitude"] = currentLat!!
            dataMap["longitude"] = currentLng!!
        }

        startNetworkTimeout {
            showFormError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_form_save_timeout),
                isEmptyState = false,
                onRetry = { validateAndSave() }
            )
        }

        if (docId.isNullOrEmpty()) {
            db.collection("kos_listings").add(dataMap)
                .addOnSuccessListener {
                    if (isRequestCompleted) return@addOnSuccessListener
                    cancelNetworkTimeout()
                    setLoading(false)
                    Toast.makeText(this, getString(R.string.msg_form_added), Toast.LENGTH_SHORT).show()
                    finish()
                }
                .addOnFailureListener {
                    if (isRequestCompleted) return@addOnFailureListener
                    showFormError(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_form_save_failed),
                        isEmptyState = false,
                        onRetry = { validateAndSave() }
                    )
                }
        } else {
            db.collection("kos_listings").document(docId).set(dataMap)
                .addOnSuccessListener {
                    if (isRequestCompleted) return@addOnSuccessListener
                    cancelNetworkTimeout()
                    setLoading(false)
                    Toast.makeText(this, getString(R.string.msg_form_updated), Toast.LENGTH_SHORT).show()
                    finish()
                }
                .addOnFailureListener {
                    if (isRequestCompleted) return@addOnFailureListener
                    showFormError(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_form_save_failed),
                        isEmptyState = false,
                        onRetry = { validateAndSave() }
                    )
                }
        }
    }

    private fun setLoading(isLoading: Boolean, message: String = getString(R.string.loading_default)) {
        binding.progressForm.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.btnSubmitForm.isEnabled = !isLoading
        tvFormStatusLabel?.text = message
        tvFormStatusLabel?.visibility = if (isLoading) View.VISIBLE else View.GONE
    }

    override fun onDestroy() {
        cancelNetworkTimeout()
        super.onDestroy()
    }
}