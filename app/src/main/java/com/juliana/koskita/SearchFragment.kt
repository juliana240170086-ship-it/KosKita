package com.juliana.koskita

import android.content.ActivityNotFoundException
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
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.juliana.koskita.databinding.FragmentSearchBinding

class SearchFragment : Fragment() {

    private var _binding: FragmentSearchBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private lateinit var adapter: KosAdapter
    private var listener: ListenerRegistration? = null
    private var fullList: List<KosItem> = emptyList()

    private var selectedType: String = ""
    private var maxPrice: Long? = null
    private var minRating: Double = 0.0
    private var selectedFacility: String = ""
    private var sortByDistance: Boolean = false
    private var isErrorState: Boolean = false

    private var tvSearchStatusLabel: TextView? = null
    private var searchStateCard: LinearLayout? = null
    private var tvSearchStateTitle: TextView? = null
    private var tvSearchStateDesc: TextView? = null
    private var btnSearchStateAction: AppCompatButton? = null
    private var searchStateCallback: (() -> Unit)? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()
        selectedType = getString(R.string.search_chip_all)

        val kosListingsCol = getString(R.string.search_col_kos_listings)
        val favoriteField = getString(R.string.search_field_favorite_user_ids)
        val docIdExtra = getString(R.string.extra_doc_id)

        applyHeaderWaveTheme()
        setupSearchStateViews()

        adapter = KosAdapter(
            items = emptyList(),
            onItemClick = { item ->
                val ctx = context ?: return@KosAdapter
                if (item.id.isBlank()) return@KosAdapter
                val intent = Intent(ctx, DetailKosActivity::class.java).apply {
                    putExtra(docIdExtra, item.id)
                }
                startActivity(intent)
            },
            onFavoriteClick = { item ->
                val ctx = context ?: return@KosAdapter
                val uid = auth.currentUser?.uid ?: return@KosAdapter
                if (!isNetworkConnected()) {
                    Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    return@KosAdapter
                }
                if (item.id.isNotBlank()) {
                    val isFav = item.favoriteUserIds.contains(uid)
                    val op = if (isFav) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
                    db.collection(kosListingsCol).document(item.id)
                        .update(favoriteField, op)
                        .addOnFailureListener {
                            Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                }
            }
        )

        binding.rvSearchKos.layoutManager = LinearLayoutManager(requireContext())
        binding.rvSearchKos.adapter = adapter

        binding.etSearchKosQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isErrorState && fullList.isEmpty()) return
                filterList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etSearchKosQuery.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                filterList()
                val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else {
                false
            }
        }

        binding.tvEmptySearchKos.setOnClickListener {
            if (isErrorState) {
                startSearchListener()
            }
        }

        bindTypeChips()
        bindFilterActions()
        startSearchListener()
    }

    private fun applyHeaderWaveTheme() {
        val b = _binding ?: return
        val ctx = context ?: return
        val isDark = ThemeManager.isDarkMode(ctx)
        b.viewHeaderWaveOverlay.setBackgroundColor(
            if (isDark) Color.parseColor("#B814100F") else Color.TRANSPARENT
        )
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
        isRequestCompleted = false
        val runnable = Runnable {
            if (!isRequestCompleted && isAdded && _binding != null) {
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

    private fun setupSearchStateViews() {
        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val colorTextPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
        val colorTextSecondary = ContextCompat.getColor(ctx, R.color.text_secondary)
        val colorCard = ContextCompat.getColor(ctx, R.color.bg_card)
        val colorBorder = ContextCompat.getColor(ctx, R.color.border_subtle)
        val colorWhite = ContextCompat.getColor(ctx, R.color.white)

        val parentGroup = binding.rvSearchKos.parent as? ViewGroup ?: return
        val rvIdx = parentGroup.indexOfChild(binding.rvSearchKos).coerceAtLeast(0)

        if (tvSearchStatusLabel == null) {
            val statusTv = TextView(ctx).apply {
                text = getString(R.string.loading_default)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(colorTextSecondary)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (4 * density).toInt()
                    bottomMargin = (6 * density).toInt()
                }
            }
            val pbIdx = parentGroup.indexOfChild(binding.progressSearchKos)
            if (pbIdx >= 0) {
                parentGroup.addView(statusTv, pbIdx + 1)
            } else {
                parentGroup.addView(statusTv, rvIdx)
            }
            tvSearchStatusLabel = statusTv
        }

        if (searchStateCard == null) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14 * density
                    setColor(colorCard)
                    setStroke((1 * density).toInt(), colorBorder)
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

            val titleTv = TextView(ctx).apply {
                textSize = 14f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(colorTextPrimary)
                gravity = Gravity.CENTER
            }

            val descTv = TextView(ctx).apply {
                textSize = 12f
                setTextColor(colorTextSecondary)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val actionBtn = AppCompatButton(ctx).apply {
                text = getString(R.string.btn_retry)
                isAllCaps = false
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(colorWhite)
                setBackgroundResource(R.drawable.bg_btn_terracotta)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (36 * density).toInt()
                ).apply {
                    topMargin = (10 * density).toInt()
                    val hPad = (18 * density).toInt()
                    setPadding(hPad, 0, hPad, 0)
                }
                setOnClickListener {
                    searchStateCallback?.invoke()
                }
            }

            card.addView(titleTv)
            card.addView(descTv)
            card.addView(actionBtn)

            parentGroup.addView(card, rvIdx)
            searchStateCard = card
            tvSearchStateTitle = titleTv
            tvSearchStateDesc = descTv
            btnSearchStateAction = actionBtn
        }
    }

    private fun setSearchLoading(isLoading: Boolean, message: String = getString(R.string.loading_default)) {
        val b = _binding ?: return
        b.progressSearchKos.visibility = if (isLoading) View.VISIBLE else View.GONE
        tvSearchStatusLabel?.text = message
        tvSearchStatusLabel?.visibility = if (isLoading) View.VISIBLE else View.GONE
    }

    private fun hideSearchStateCard() {
        isErrorState = false
        searchStateCard?.visibility = View.GONE
        _binding?.tvEmptySearchKos?.visibility = View.GONE
        searchStateCallback = null
    }

    private fun showSearchStateCard(
        title: String,
        detail: String,
        isError: Boolean,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        cancelNetworkTimeout()
        setSearchLoading(false)
        val b = _binding ?: return
        b.tvEmptySearchKos.visibility = View.GONE
        b.rvSearchKos.visibility = View.GONE
        isErrorState = isError

        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val colorCard = ContextCompat.getColor(ctx, R.color.bg_card)
        val colorAccentPink = ContextCompat.getColor(ctx, R.color.accent_soft_pink)
        val colorBorder = ContextCompat.getColor(ctx, R.color.border_subtle)
        val colorTextPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
        val colorHeartRed = ContextCompat.getColor(ctx, R.color.heart_red)

        (searchStateCard?.background as? GradientDrawable)?.apply {
            if (isError) {
                setColor(colorAccentPink)
                setStroke((1 * density).toInt(), colorHeartRed)
            } else {
                setColor(colorCard)
                setStroke((1 * density).toInt(), colorBorder)
            }
        }

        tvSearchStateTitle?.text = title
        tvSearchStateTitle?.setTextColor(if (isError) colorHeartRed else colorTextPrimary)
        tvSearchStateDesc?.text = detail
        searchStateCallback = onAction
        if (onAction != null) {
            btnSearchStateAction?.text = actionLabel ?: getString(R.string.btn_retry)
            btnSearchStateAction?.visibility = View.VISIBLE
        } else {
            btnSearchStateAction?.visibility = View.GONE
        }
        searchStateCard?.visibility = View.VISIBLE

        if (isError) {
            Toast.makeText(ctx, title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startSearchListener() {
        val currentBinding = _binding ?: return
        listener?.remove()

        if (!isNetworkConnected() && fullList.isEmpty()) {
            adapter.updateData(emptyList())
            showSearchStateCard(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isError = true,
                actionLabel = getString(R.string.btn_retry),
                onAction = { startSearchListener() }
            )
            return
        }

        hideSearchStateCard()
        setSearchLoading(true, getString(R.string.loading_default))
        currentBinding.tvEmptySearchKos.visibility = View.GONE

        if (fullList.isEmpty()) {
            startNetworkTimeout {
                listener?.remove()
                if (fullList.isEmpty()) {
                    adapter.updateData(emptyList())
                    showSearchStateCard(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_network_timeout_detail),
                        isError = true,
                        actionLabel = getString(R.string.btn_retry),
                        onAction = { startSearchListener() }
                    )
                } else {
                    setSearchLoading(false)
                }
            }
        }

        val kosListingsCol = getString(R.string.search_col_kos_listings)
        listener = db.collection(kosListingsCol)
            .addSnapshotListener { snapshots, error ->
                val b = _binding ?: return@addSnapshotListener
                if (!isAdded) return@addSnapshotListener
                cancelNetworkTimeout()
                setSearchLoading(false)
                b.progressSearchKos.visibility = View.GONE

                if (error != null) {
                    if (fullList.isEmpty()) {
                        adapter.updateData(emptyList())
                        showSearchStateCard(
                            title = getString(R.string.err_network_title),
                            detail = getString(R.string.err_network_offline_detail),
                            isError = true,
                            actionLabel = getString(R.string.btn_retry),
                            onAction = { startSearchListener() }
                        )
                    } else {
                        context?.let {
                            Toast.makeText(it, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@addSnapshotListener
                }

                isErrorState = false
                fullList = snapshots?.documents?.mapNotNull { doc ->
                    doc.toObject(KosItem::class.java)?.copy(id = doc.id)
                } ?: emptyList()
                filterList()
            }
    }

    private fun bindTypeChips() {
        val currentBinding = _binding ?: return
        val chipAllLabel = getString(R.string.search_chip_all)
        val chips = listOf(
            currentBinding.chipTypeAll to chipAllLabel,
            currentBinding.chipTypePutri to getString(R.string.search_chip_putri),
            currentBinding.chipTypePutra to getString(R.string.search_chip_putra),
            currentBinding.chipTypeEksklusif to getString(R.string.search_chip_eksklusif)
        )

        fun updateChipAppearance() {
            val ctx = context ?: return
            val inactiveText = ContextCompat.getColor(ctx, R.color.text_primary)
            val activeText = ContextCompat.getColor(ctx, R.color.white)
            chips.forEach { (chipView, typeName) ->
                val active = selectedType.equals(typeName, ignoreCase = true)
                chipView.setBackgroundResource(
                    if (active) R.drawable.bg_btn_terracotta else R.drawable.bg_card_white
                )
                chipView.setTextColor(if (active) activeText else inactiveText)
            }
        }

        updateChipAppearance()

        chips.forEach { (chipView, typeName) ->
            chipView.setOnClickListener {
                selectedType = typeName
                updateChipAppearance()
                filterList()
            }
        }
    }

    private fun openMapApp() {
        val ctx = context ?: return
        val typedQuery = _binding?.etSearchKosQuery?.text?.toString()?.trim().orEmpty()
        val searchLabel = typedQuery.ifEmpty { getString(R.string.detail_check_map_hint) }
        val encoded = Uri.encode(searchLabel)

        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")))
        } catch (_: ActivityNotFoundException) {
            try {
                val baseWebUrl = getString(R.string.search_maps_web_query_url)
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("$baseWebUrl$encoded")
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(ctx, getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resetAllFilters() {
        val b = _binding ?: return
        selectedType = getString(R.string.search_chip_all)
        maxPrice = null
        minRating = 0.0
        selectedFacility = ""
        sortByDistance = false
        b.etSearchKosQuery.text?.clear()
        b.btnFilterPriceSearch.text = getString(R.string.hint_price_month)
        b.btnFilterRatingSearch.text = getString(R.string.section_category)
        b.btnFilterFacilitySearch.text = getString(R.string.hint_facilities)
        b.btnFilterDistanceSearch.text = getString(R.string.hint_distance)
        bindTypeChips()
        filterList()
    }

    private fun bindFilterActions() {
        binding.btnOpenMapSearch.setOnClickListener { openMapApp() }
        binding.bannerMapBottomSearch.setOnClickListener { openMapApp() }
        binding.btnSeeInMapBottom.setOnClickListener { openMapApp() }

        binding.btnResetFilterSearch.setOnClickListener {
            resetAllFilters()
        }

        val priceTier1 = getString(R.string.search_price_tier_1).toLongOrNull() ?: 500_000L
        val priceTier2 = getString(R.string.search_price_tier_2).toLongOrNull() ?: 750_000L
        val priceTier3 = getString(R.string.search_price_tier_3).toLongOrNull() ?: 1_000_000L

        val showPriceDialog = {
            val ctx = context
            if (ctx != null) {
                val options = arrayOf(
                    getString(R.string.see_all),
                    getString(R.string.price_500k),
                    getString(R.string.price_750k),
                    getString(R.string.price_1000k)
                )
                AlertDialog.Builder(ctx)
                    .setTitle(getString(R.string.hint_price_month))
                    .setItems(options) { _, which ->
                        maxPrice = when (which) {
                            1 -> priceTier1
                            2 -> priceTier2
                            3 -> priceTier3
                            else -> null
                        }
                        binding.btnFilterPriceSearch.text = when (maxPrice) {
                            priceTier1 -> getString(R.string.price_short_500k)
                            priceTier2 -> getString(R.string.price_short_750k)
                            priceTier3 -> getString(R.string.price_short_1000k)
                            else -> getString(R.string.hint_price_month)
                        }
                        filterList()
                    }
                    .show()
            }
        }
        binding.btnFilterPriceSearch.setOnClickListener { showPriceDialog() }
        binding.btnQuickFilterSearch.setOnClickListener { showPriceDialog() }

        val ratingTier1 = getString(R.string.search_rating_tier_1).toDoubleOrNull() ?: 4.5
        val ratingTier2 = getString(R.string.search_rating_tier_2).toDoubleOrNull() ?: 4.7

        binding.btnFilterRatingSearch.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val rating45 = getString(R.string.rating_4_5_plus)
            val rating47 = getString(R.string.rating_4_7_plus)
            val options = arrayOf(getString(R.string.see_all), rating45, rating47)
            AlertDialog.Builder(ctx)
                .setTitle(getString(R.string.section_category))
                .setItems(options) { _, which ->
                    minRating = when (which) {
                        1 -> ratingTier1
                        2 -> ratingTier2
                        else -> 0.0
                    }
                    binding.btnFilterRatingSearch.text = when (which) {
                        1 -> rating45
                        2 -> rating47
                        else -> getString(R.string.section_category)
                    }
                    filterList()
                }
                .show()
        }

        binding.btnFilterFacilitySearch.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val options = arrayOf(
                getString(R.string.see_all),
                getString(R.string.facility_wifi),
                getString(R.string.facility_ac),
                getString(R.string.facility_bathroom),
                getString(R.string.facility_parking),
                getString(R.string.facility_laundry)
            )
            AlertDialog.Builder(ctx)
                .setTitle(getString(R.string.hint_facilities))
                .setItems(options) { _, which ->
                    selectedFacility = if (which == 0) "" else options[which]
                    binding.btnFilterFacilitySearch.text =
                        selectedFacility.ifEmpty { getString(R.string.hint_facilities) }
                    filterList()
                }
                .show()
        }

        binding.btnFilterDistanceSearch.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            sortByDistance = !sortByDistance
            binding.btnFilterDistanceSearch.text = if (sortByDistance) {
                getString(R.string.detail_check_map_hint)
            } else {
                getString(R.string.hint_distance)
            }
            filterList()
        }
    }

    private fun filterList() {
        val currentBinding = _binding ?: return
        val chipAllLabel = getString(R.string.search_chip_all)

        val query = currentBinding.etSearchKosQuery.text.toString().trim().lowercase()
        val currentMax = maxPrice

        var result = fullList.filter { item ->
            val matchQuery = query.isEmpty() ||
                    item.kosName.lowercase().contains(query) ||
                    item.address.lowercase().contains(query) ||
                    item.facilities.lowercase().contains(query) ||
                    item.distanceText.lowercase().contains(query)

            val matchType = selectedType.equals(chipAllLabel, ignoreCase = true) ||
                    item.kosType.contains(selectedType, ignoreCase = true)

            val matchPrice = currentMax == null || item.pricePerMonth <= currentMax

            val matchRating = item.rating >= minRating

            val matchFacility = selectedFacility.isEmpty() ||
                    item.facilities.contains(selectedFacility, ignoreCase = true)

            matchQuery && matchType && matchPrice && matchRating && matchFacility
        }

        result = if (sortByDistance) {
            result.sortedBy { it.distanceText.lowercase() }
        } else {
            result.sortedByDescending { it.createdAt }
        }

        adapter.updateData(result)
        if (result.isEmpty()) {
            currentBinding.rvSearchKos.visibility = View.GONE
            val hasFilter = query.isNotEmpty() || !selectedType.equals(chipAllLabel, ignoreCase = true) ||
                    currentMax != null || minRating > 0.0 || selectedFacility.isNotEmpty()
            if (hasFilter) {
                showSearchStateCard(
                    title = getString(R.string.empty_search),
                    detail = getString(R.string.hint_search_query),
                    isError = false,
                    actionLabel = getString(R.string.see_all),
                    onAction = { resetAllFilters() }
                )
            } else {
                showSearchStateCard(
                    title = getString(R.string.empty_data_home),
                    detail = getString(R.string.home_subtitle),
                    isError = false,
                    actionLabel = getString(R.string.btn_retry),
                    onAction = { startSearchListener() }
                )
            }
        } else {
            hideSearchStateCard()
            currentBinding.rvSearchKos.visibility = View.VISIBLE
        }
    }

    override fun onDestroyView() {
        cancelNetworkTimeout()
        super.onDestroyView()
        listener?.remove()
        listener = null
        tvSearchStatusLabel = null
        searchStateCard = null
        tvSearchStateTitle = null
        tvSearchStateDesc = null
        btnSearchStateAction = null
        searchStateCallback = null
        _binding = null
    }
}