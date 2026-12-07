package com.juliana.koskita

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.juliana.koskita.databinding.FragmentProfileBinding
import com.juliana.koskita.databinding.ItemKosBinding
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.util.Locale

class ProfileFragment : Fragment() {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore

    private var myKosListener: ListenerRegistration? = null
    private var favListener: ListenerRegistration? = null
    private var activityListener: ListenerRegistration? = null

    private var myKosList: List<KosItem> = emptyList()
    private var favoriteIds: Set<String> = emptySet()

    private var currentAvatarBitmap: Bitmap? = null
    private var currentAvatarUrl: String = ""
    private var selectedPhotoUri: Uri? = null
    private var onPhotoSelectedCallback: ((Uri) -> Unit)? = null

    private val pickPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedPhotoUri = uri
            onPhotoSelectedCallback?.invoke(uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        binding.rvMyKos.layoutManager = LinearLayoutManager(requireContext())

        hideUploadPhotoControlsOnProfile()
        bindUserIdentity()
        bindActions()
        startRealtimeListeners()
        applyHeaderWaveTheme()
    }

    private fun applyHeaderWaveTheme() {
        val b = _binding ?: return
        val ctx = context ?: return
        val isDark = ThemeManager.isDarkMode(ctx)

        if (isDark) {
            b.viewHeaderWaveOverlay.setBackgroundColor(Color.parseColor("#B314100F"))
            b.tvProfileHeaderTitle.setTextColor(ContextCompat.getColor(ctx, R.color.white))
        } else {
            b.viewHeaderWaveOverlay.setBackgroundColor(Color.TRANSPARENT)
            b.tvProfileHeaderTitle.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        }
    }

    private fun hideUploadPhotoControlsOnProfile() {
        val currentBinding = _binding ?: return
        currentBinding.btnChangeAvatarBadge.visibility = View.GONE
        currentBinding.cardQuickUploadPhoto.visibility = View.GONE
    }

    private fun decodeBitmapFromUri(uri: Uri, maxSide: Int = 512): Bitmap? {
        val ctx = context ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxSide || bounds.outHeight / sampleSize > maxSide) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            ctx.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun bitmapToBase64(bitmap: Bitmap, quality: Int = 75): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun decodeBase64ToBitmap(base64Str: String): Bitmap? {
        if (base64Str.isBlank()) return null
        val ctx = context ?: return null
        val base64Prefix = ctx.getString(R.string.profile_base64_prefix)
        return try {
            val clean = base64Str.substringAfter(base64Prefix, base64Str)
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun applyAvatarToView(
        imageView: ImageView,
        bitmap: Bitmap? = currentAvatarBitmap,
        urlOrUri: String = currentAvatarUrl
    ) {
        imageView.imageTintList = null
        imageView.clearColorFilter()
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP

        if (bitmap != null) {
            imageView.setImageBitmap(bitmap)
            return
        }

        if (urlOrUri.isNotBlank() && context != null) {
            Glide.with(requireContext())
                .load(urlOrUri)
                .placeholder(android.R.drawable.ic_menu_myplaces)
                .error(android.R.drawable.ic_menu_myplaces)
                .into(imageView)
        } else {
            imageView.setImageResource(android.R.drawable.ic_menu_myplaces)
        }
    }

    private fun bindUserIdentity() {
        val currentBinding = _binding ?: return
        val user = auth.currentUser
        val uid = user?.uid.orEmpty()

        val displayName = user?.displayName?.trim().orEmpty().ifBlank { getString(R.string.app_name) }
        val emailText = user?.email?.trim().orEmpty()

        currentBinding.tvProfileName.text = displayName
        currentBinding.tvProfileEmail.text = emailText
        applyAvatarToView(currentBinding.ivProfileAvatar)

        if (uid.isNotBlank()) {
            val usersCol = getString(R.string.profile_col_users)
            val fullNameField = getString(R.string.profile_field_full_name)
            val nameField = getString(R.string.profile_field_name)
            val avatarBase64Field = getString(R.string.profile_field_avatar_base64)
            val photoUrlField = getString(R.string.profile_field_photo_url)
            val avatarUrlField = getString(R.string.profile_field_avatar_url)

            db.collection(usersCol).document(uid).get()
                .addOnSuccessListener { doc ->
                    val b = _binding ?: return@addOnSuccessListener
                    if (!doc.exists()) return@addOnSuccessListener

                    val savedName = doc.getString(fullNameField)?.trim()
                        ?: doc.getString(nameField)?.trim()
                    val savedBase64 = doc.getString(avatarBase64Field)?.trim().orEmpty()
                    val savedUrl = doc.getString(photoUrlField)?.trim()
                        ?: doc.getString(avatarUrlField)?.trim().orEmpty()

                    if (!savedName.isNullOrEmpty()) {
                        b.tvProfileName.text = savedName
                    }

                    val decodedBmp = decodeBase64ToBitmap(savedBase64)
                    if (decodedBmp != null) {
                        currentAvatarBitmap = decodedBmp
                        currentAvatarUrl = savedUrl
                        applyAvatarToView(b.ivProfileAvatar, bitmap = decodedBmp, urlOrUri = "")
                    } else if (savedUrl.isNotEmpty() && (savedUrl.startsWith("http") || savedUrl.startsWith("https"))) {
                        currentAvatarUrl = savedUrl
                        applyAvatarToView(b.ivProfileAvatar, bitmap = null, urlOrUri = savedUrl)
                    }
                }
        }
    }

    private fun openEditProfileDialog() {
        val ctx = context ?: return
        val currentBinding = _binding ?: return
        val density = ctx.resources.displayMetrics.density
        val pad = (18 * density).toInt()

        val colorSurfaceAlt = ContextCompat.getColor(ctx, R.color.bg_surface_alt)
        val colorPrimary = ContextCompat.getColor(ctx, R.color.primary_terracotta)
        val imageMime = ctx.getString(R.string.profile_mime_image_all)
        val usersCol = ctx.getString(R.string.profile_col_users)
        val fullNameField = ctx.getString(R.string.profile_field_full_name)
        val avatarBase64Field = ctx.getString(R.string.profile_field_avatar_base64)
        val photoUrlField = ctx.getString(R.string.profile_field_photo_url)

        val currentName = currentBinding.tvProfileName.text?.toString().orEmpty()
        var tempUri: Uri? = selectedPhotoUri
        var tempBitmap: Bitmap? = tempUri?.let { decodeBitmapFromUri(it) } ?: currentAvatarBitmap
        var previewView: ImageView? = null

        onPhotoSelectedCallback = { pickedUri ->
            tempUri = pickedUri
            tempBitmap = decodeBitmapFromUri(pickedUri)
            previewView?.let { iv ->
                applyAvatarToView(iv, bitmap = tempBitmap, urlOrUri = pickedUri.toString())
            }
        }

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val ivPreview = ImageView(ctx).apply {
            setBackgroundColor(colorSurfaceAlt)
            layoutParams = LinearLayout.LayoutParams((104 * density).toInt(), (104 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (10 * density).toInt()
            }
            applyAvatarToView(this, bitmap = tempBitmap, urlOrUri = tempUri?.toString() ?: currentAvatarUrl)
        }
        previewView = ivPreview

        val btnPickPhoto = AppCompatButton(ctx).apply {
            text = getString(R.string.btn_choose_gallery)
            isAllCaps = false
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_card_white)
            setTextColor(colorPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (42 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            setOnClickListener {
                pickPhotoLauncher.launch(imageMime)
            }
        }

        val input = EditText(ctx).apply {
            setText(currentName)
            hint = getString(R.string.hint_full_name)
            textSize = 14f
        }

        container.addView(ivPreview)
        container.addView(btnPickPhoto)
        container.addView(input)

        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.title_edit_profile))
            .setView(container)
            .setPositiveButton(getString(R.string.btn_save)) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty()) {
                    Toast.makeText(ctx, getString(R.string.err_empty_name), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                _binding?.tvProfileName?.text = newName

                val updates = mutableMapOf<String, Any>(fullNameField to newName)
                val finalBitmap = tempBitmap ?: tempUri?.let { decodeBitmapFromUri(it) }
                if (finalBitmap != null) {
                    currentAvatarBitmap = finalBitmap
                    val encoded = bitmapToBase64(finalBitmap)
                    updates[avatarBase64Field] = encoded
                    tempUri?.let { updates[photoUrlField] = it.toString() }
                    _binding?.ivProfileAvatar?.let { avatarIv ->
                        applyAvatarToView(avatarIv, bitmap = finalBitmap, urlOrUri = "")
                    }
                } else {
                    tempUri?.let { chosen ->
                        val uriStr = chosen.toString()
                        currentAvatarUrl = uriStr
                        updates[photoUrlField] = uriStr
                        _binding?.ivProfileAvatar?.let { avatarIv ->
                            applyAvatarToView(avatarIv, bitmap = null, urlOrUri = uriStr)
                        }
                    }
                }

                val uid = auth.currentUser?.uid
                if (!uid.isNullOrBlank()) {
                    db.collection(usersCol).document(uid)
                        .set(updates, SetOptions.merge())
                        .addOnSuccessListener {
                            if (context != null) {
                                Toast.makeText(
                                    context,
                                    getString(R.string.msg_profile_saved),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                } else {
                    Toast.makeText(ctx, getString(R.string.msg_profile_updated), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun bindActions() {
        binding.btnEditProfile.setOnClickListener {
            openEditProfileDialog()
        }

        binding.btnProfileSettings.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val isDark = ThemeManager.isDarkMode(ctx)
            Toast.makeText(
                ctx,
                if (isDark) getString(R.string.msg_theme_dark) else getString(R.string.msg_theme_light),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.cardStatMyKos.setOnClickListener {
            binding.rvMyKos.requestFocus()
        }

        binding.cardStatFavorite.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_favorite)
        }

        binding.cardStatActivity.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_bill)
        }

        binding.cardQuickAddKos.setOnClickListener {
            startActivity(Intent(requireContext(), FormKosActivity::class.java))
        }

        binding.cardQuickBookingHistory.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_bill)
        }

        binding.cardQuickHelp.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            AlertDialog.Builder(ctx)
                .setTitle(getString(R.string.dialog_help_title))
                .setMessage(getString(R.string.dialog_help_message))
                .setPositiveButton(getString(R.string.btn_close), null)
                .show()
        }

        binding.btnLogoutProfile.setOnClickListener {
            auth.signOut()
            val intent = Intent(requireContext(), LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
        }
    }

    private fun startRealtimeListeners() {
        val uid = auth.currentUser?.uid ?: return
        val kosListingsCol = getString(R.string.profile_col_kos_listings)
        val ownerIdField = getString(R.string.profile_field_owner_id)
        val usersCol = getString(R.string.profile_col_users)
        val favoritesSubcol = getString(R.string.profile_subcol_favorites)
        val dailyRecordsCol = getString(R.string.profile_col_daily_records)
        val userIdField = getString(R.string.profile_field_user_id)

        myKosListener = db.collection(kosListingsCol)
            .whereEqualTo(ownerIdField, uid)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val items = snapshots?.documents?.mapNotNull { doc ->
                    doc.toObject(KosItem::class.java)?.copy(id = doc.id)
                } ?: emptyList()

                myKosList = items
                _binding?.tvStatMyKosCount?.text = items.size.toString()
                _binding?.tvMyKosCountBadge?.text = getString(R.string.badge_kos_count, items.size)

                _binding?.layoutEmptyMyKos?.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                _binding?.rvMyKos?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                _binding?.rvMyKos?.adapter = OwnerKosAdapter(myKosList)
            }

        favListener = db.collection(usersCol).document(uid).collection(favoritesSubcol)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val ids = snapshots?.documents?.map { it.id }?.toSet() ?: emptySet()
                favoriteIds = ids
                _binding?.tvStatFavoriteCount?.text = ids.size.toString()
                _binding?.rvMyKos?.adapter?.notifyDataSetChanged()
            }

        activityListener = db.collection(dailyRecordsCol)
            .whereEqualTo(userIdField, uid)
            .addSnapshotListener { snapshots, _ ->
                if (_binding == null) return@addSnapshotListener
                val count = snapshots?.size() ?: 0
                _binding?.tvStatActivityCount?.text = count.toString()
            }
    }

    private fun toggleFavorite(kosId: String) {
        val uid = auth.currentUser?.uid ?: return
        if (kosId.isBlank()) return
        val usersCol = getString(R.string.profile_col_users)
        val favoritesSubcol = getString(R.string.profile_subcol_favorites)
        val kosIdField = getString(R.string.profile_field_kos_id)
        val savedAtField = getString(R.string.profile_field_saved_at)

        val favRef = db.collection(usersCol).document(uid).collection(favoritesSubcol).document(kosId)
        if (favoriteIds.contains(kosId)) {
            favRef.delete()
        } else {
            favRef.set(mapOf(kosIdField to kosId, savedAtField to System.currentTimeMillis()))
        }
    }

    inner class OwnerKosAdapter(private val items: List<KosItem>) :
        RecyclerView.Adapter<OwnerKosAdapter.OwnerKosVH>() {

        inner class OwnerKosVH(val b: ItemKosBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): OwnerKosVH {
            val b = ItemKosBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return OwnerKosVH(b)
        }

        override fun onBindViewHolder(holder: OwnerKosVH, position: Int) {
            val item = items[position]
            val ctx = holder.b.root.context
            val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                maximumFractionDigits = 0
            }

            val colorPrimary = ContextCompat.getColor(ctx, R.color.primary_terracotta)
            val colorTextPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
            val colorTextSecondary = ContextCompat.getColor(ctx, R.color.text_secondary)
            val colorHeart = ContextCompat.getColor(ctx, R.color.heart_red)
            val colorWhite = ContextCompat.getColor(ctx, R.color.white)
            val colorStatusPaid = ContextCompat.getColor(ctx, R.color.star_yellow)
            val ratingDecimalFmt = ctx.getString(R.string.profile_rating_decimal_format)
            val docIdExtra = ctx.getString(R.string.extra_doc_id)

            val rootView = holder.b.root
            if (rootView is ViewGroup) {
                rootView.removeAllViews()
                val density = ctx.resources.displayMetrics.density
                val pad = (12 * density).toInt()

                val cardRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_card_white)
                    setPadding(pad, pad, pad, pad)
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val ivKos = ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        (88 * density).toInt(),
                        (88 * density).toInt()
                    ).apply { marginEnd = (12 * density).toInt() }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (item.imageUrl.isNotEmpty()) {
                        Glide.with(ctx)
                            .load(item.imageUrl)
                            .placeholder(R.drawable.bg_building_welcome)
                            .error(R.drawable.bg_building_welcome)
                            .into(this)
                    } else {
                        setImageResource(R.drawable.bg_building_welcome)
                    }
                }

                val infoCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }

                val tvStatus = TextView(ctx).apply {
                    text = ctx.getString(R.string.status_available)
                    textSize = 11f
                    setTextColor(colorStatusPaid)
                }

                val tvName = TextView(ctx).apply {
                    text = item.kosName
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colorTextPrimary)
                }

                val tvAddr = TextView(ctx).apply {
                    text = ctx.getString(R.string.detail_address_prefix, item.address)
                    textSize = 12f
                    setTextColor(colorTextSecondary)
                }

                val ratingStr = if (item.rating > 0.0) {
                    String.format(Locale.US, ratingDecimalFmt, item.rating)
                } else {
                    ctx.getString(R.string.profile_default_rating)
                }
                val reviewCount = if (item.reviewCount > 0) {
                    item.reviewCount
                } else {
                    ctx.getString(R.string.profile_default_review_count).toIntOrNull() ?: 25
                }
                val tvRate = TextView(ctx).apply {
                    text = ctx.getString(R.string.detail_rating_format, ratingStr, reviewCount)
                    textSize = 11.5f
                    setTextColor(colorPrimary)
                }

                val tvPrice = TextView(ctx).apply {
                    text = rupiah.format(item.pricePerMonth)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colorPrimary)
                }

                val btnDetail = TextView(ctx).apply {
                    text = ctx.getString(R.string.btn_view_detail_kos)
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colorWhite)
                    setBackgroundResource(R.drawable.bg_btn_terracotta)
                    setPadding(
                        (12 * density).toInt(),
                        (6 * density).toInt(),
                        (12 * density).toInt(),
                        (6 * density).toInt()
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6 * density).toInt() }
                }

                val isFav = favoriteIds.contains(item.id)
                val btnFav = TextView(ctx).apply {
                    text = if (isFav) {
                        ctx.getString(R.string.icon_heart_filled)
                    } else {
                        ctx.getString(R.string.icon_heart_outline)
                    }
                    textSize = 20f
                    setTextColor(colorHeart)
                    setPadding(
                        (8 * density).toInt(),
                        (4 * density).toInt(),
                        (4 * density).toInt(),
                        (4 * density).toInt()
                    )
                    setOnClickListener { toggleFavorite(item.id) }
                }

                infoCol.addView(tvStatus)
                infoCol.addView(tvName)
                infoCol.addView(tvAddr)
                infoCol.addView(tvRate)
                infoCol.addView(tvPrice)
                infoCol.addView(btnDetail)

                cardRow.addView(ivKos)
                cardRow.addView(infoCol)
                cardRow.addView(btnFav)
                rootView.addView(cardRow)

                val openDetail = View.OnClickListener {
                    val intent = Intent(ctx, DetailKosActivity::class.java).apply {
                        putExtra(docIdExtra, item.id)
                    }
                    ctx.startActivity(intent)
                }
                btnDetail.setOnClickListener(openDetail)
                cardRow.setOnClickListener(openDetail)
            }
        }

        override fun getItemCount(): Int = items.size
    }

    override fun onDestroyView() {
        super.onDestroyView()
        myKosListener?.remove()
        favListener?.remove()
        activityListener?.remove()
        _binding = null
    }
}