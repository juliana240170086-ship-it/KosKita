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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.text.NumberFormat
import java.util.Locale

class HomeFragment : Fragment() {

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private var kosListener: ListenerRegistration? = null
    private var notifBadgeListener: (() -> Unit)? = null
    private var homeRootView: View? = null

    private var allKosList: List<KosItem> = emptyList()
    private var selectedCategory: String = ""
    private var searchKeyword: String = ""
    private var maxPriceFilter: Long? = null
    private var isPromoCheapActive: Boolean = false
    private var isErrorStateActive: Boolean = false

    private var tvGreetingHome: TextView? = null
    private var etSearchHome: EditText? = null
    private var btnCekPromoBottomHome: TextView? = null
    private var progressHome: ProgressBar? = null
    private var tvEmptyHome: TextView? = null
    private var rvKosHome: RecyclerView? = null

    private var tvHomeStatusLabel: TextView? = null
    private var homeStateCard: LinearLayout? = null
    private var tvHomeStateTitle: TextView? = null
    private var tvHomeStateDesc: TextView? = null
    private var btnHomeStateAction: AppCompatButton? = null
    private var homeStateCallback: (() -> Unit)? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val root = inflater.inflate(R.layout.fragment_home, container, false)
        homeRootView = root

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()
        selectedCategory = getString(R.string.home_cat_all)

        tvGreetingHome = root.findViewById(R.id.tvGreetingHome)
        etSearchHome = root.findViewById(R.id.etSearchHome)
        btnCekPromoBottomHome = root.findViewById(R.id.btnCekPromoBottomHome)
        progressHome = root.findViewById(R.id.progressHome)
        tvEmptyHome = root.findViewById(R.id.tvEmptyHome)
        rvKosHome = root.findViewById(R.id.rvKosHome)

        applyHeaderWaveTheme(root)
        setupHomeStateViews(root)
        bindGreetingUser()
        bindSearchInput()
        bindActions(root)
        setupKosRealtimeListener()

        return root
    }

    private fun applyHeaderWaveTheme(root: View) {
        val ctx = root.context
        val isDark = ThemeManager.isDarkMode(ctx)
        root.findViewById<View>(R.id.viewHeaderWaveOverlay)?.setBackgroundColor(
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
            if (!isRequestCompleted && isAdded && view != null) {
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

    private fun setupHomeStateViews(root: View) {
        val ctx = root.context
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)
        val anchorView = rvKosHome ?: progressHome ?: return
        val parentGroup = anchorView.parent as? ViewGroup ?: return
        val idx = parentGroup.indexOfChild(anchorView).coerceAtLeast(0)

        if (tvHomeStatusLabel == null) {
            val statusTv = TextView(ctx).apply {
                text = getString(R.string.loading_default)
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }
            val pbIdx = progressHome?.let { parentGroup.indexOfChild(it) } ?: -1
            if (pbIdx >= 0) {
                parentGroup.addView(statusTv, pbIdx + 1)
            } else {
                parentGroup.addView(statusTv, idx)
            }
            tvHomeStatusLabel = statusTv
        }

        if (homeStateCard == null) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14 * density
                    setColor(if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF"))
                    setStroke(
                        (1 * density).toInt(),
                        if (isNight) Color.parseColor("#4A3B36") else Color.parseColor("#E5D8D0")
                    )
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
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                gravity = Gravity.CENTER
            }

            val descTv = TextView(ctx).apply {
                textSize = 12f
                setTextColor(if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E"))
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
                setTextColor(Color.WHITE)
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
                    homeStateCallback?.invoke()
                }
            }

            card.addView(titleTv)
            card.addView(descTv)
            card.addView(actionBtn)

            parentGroup.addView(card, idx)
            homeStateCard = card
            tvHomeStateTitle = titleTv
            tvHomeStateDesc = descTv
            btnHomeStateAction = actionBtn
        }
    }

    private fun setHomeLoading(isLoading: Boolean, message: String = getString(R.string.loading_default)) {
        progressHome?.visibility = if (isLoading) View.VISIBLE else View.GONE
        tvHomeStatusLabel?.text = message
        tvHomeStatusLabel?.visibility = if (isLoading) View.VISIBLE else View.GONE
    }

    private fun hideHomeStateCard() {
        isErrorStateActive = false
        homeStateCard?.visibility = View.GONE
        tvEmptyHome?.visibility = View.GONE
        homeStateCallback = null
    }

    private fun showHomeStateCard(
        title: String,
        detail: String,
        isError: Boolean,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        cancelNetworkTimeout()
        setHomeLoading(false)
        tvEmptyHome?.visibility = View.GONE
        rvKosHome?.visibility = View.GONE
        isErrorStateActive = isError

        val ctx = context ?: return
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)

        (homeStateCard?.background as? GradientDrawable)?.apply {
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

        tvHomeStateTitle?.text = title
        tvHomeStateTitle?.setTextColor(
            if (isError) Color.parseColor("#C62828")
            else ContextCompat.getColor(ctx, R.color.text_primary)
        )
        tvHomeStateDesc?.text = detail
        homeStateCallback = onAction
        if (onAction != null) {
            btnHomeStateAction?.text = actionLabel ?: getString(R.string.btn_retry)
            btnHomeStateAction?.visibility = View.VISIBLE
        } else {
            btnHomeStateAction?.visibility = View.GONE
        }
        homeStateCard?.visibility = View.VISIBLE

        if (isError) {
            Toast.makeText(ctx, title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindGreetingUser() {
        val displayName = auth.currentUser?.displayName?.trim()
            ?.substringBefore(" ")
            ?.takeIf { it.isNotEmpty() }
        tvGreetingHome?.text = if (displayName != null) {
            getString(R.string.home_greeting_user, displayName)
        } else {
            getString(R.string.greeting_default)
        }
    }

    private fun bindSearchInput() {
        etSearchHome?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchKeyword = s?.toString()?.trim().orEmpty()
                if (isErrorStateActive && allKosList.isEmpty()) return
                applyFiltersAndRender()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun setupNotificationBell(root: View, bellBtn: ImageButton) {
        val ctx = bellBtn.context
        val density = ctx.resources.displayMetrics.density
        val badgeTag = getString(R.string.home_notif_badge_tag)

        PaymentDueNotifier.startRealtimeForCurrentUser(ctx)

        val badgeTv = TextView(ctx).apply {
            tag = badgeTag
            textSize = 10f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#C62828"))
            gravity = Gravity.CENTER
            val padH = (5 * density).toInt()
            val padV = (1 * density).toInt()
            setPadding(padH, padV, padH, padV)
            visibility = View.GONE
        }

        val parentGroup = bellBtn.parent as? ViewGroup
        if (parentGroup != null && parentGroup.findViewWithTag<View>(badgeTag) == null) {
            if (parentGroup is FrameLayout) {
                badgeTv.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                }
            } else {
                badgeTv.layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            parentGroup.addView(badgeTv)
        }

        val refreshBadge: () -> Unit = {
            if (isAdded && view != null) {
                val unread = PaymentDueNotifier.getUnreadCount()
                val targetBadge = root.findViewWithTag<TextView>(badgeTag)
                if (targetBadge != null) {
                    if (unread > 0) {
                        targetBadge.text = if (unread > 99) {
                            getString(R.string.home_badge_max)
                        } else {
                            unread.toString()
                        }
                        targetBadge.visibility = View.VISIBLE
                    } else {
                        targetBadge.visibility = View.GONE
                    }
                }
            }
        }

        notifBadgeListener?.let { PaymentDueNotifier.unregisterListener(it) }
        notifBadgeListener = refreshBadge
        PaymentDueNotifier.registerListener(refreshBadge)
        refreshBadge()

        bellBtn.setOnClickListener {
            PaymentDueNotifier.showInboxSheet(ctx)
        }
    }

    private fun bindActions(root: View) {
        val catAll = getString(R.string.home_cat_all)
        val catPutri = getString(R.string.home_cat_putri)
        val catPutra = getString(R.string.home_cat_putra)
        val catEksklusif = getString(R.string.home_cat_eksklusif)
        val promoMaxPrice = getString(R.string.home_promo_max_price).toLongOrNull() ?: 650_000L

        root.findViewById<ImageButton>(R.id.btnNotifHome)?.let { bellBtn ->
            setupNotificationBell(root, bellBtn)
        }

        root.findViewById<ImageButton>(R.id.btnProfileAvatarHome)?.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_profile)
        }

        root.findViewById<ImageButton>(R.id.btnFilterKosHome)?.setOnClickListener {
            val options = arrayOf(
                getString(R.string.see_all),
                getString(R.string.kos_type_putri),
                getString(R.string.kos_type_putra),
                getString(R.string.kos_type_eksklusif)
            )
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.section_category))
                .setItems(options) { _, which ->
                    when (which) {
                        1 -> {
                            selectedCategory = catPutri
                            maxPriceFilter = null
                            isPromoCheapActive = false
                        }
                        2 -> {
                            selectedCategory = catPutra
                            maxPriceFilter = null
                            isPromoCheapActive = false
                        }
                        3 -> {
                            selectedCategory = catEksklusif
                            maxPriceFilter = null
                            isPromoCheapActive = false
                        }
                        else -> {
                            selectedCategory = catAll
                            maxPriceFilter = null
                            isPromoCheapActive = false
                        }
                    }
                    updatePromoButtonState()
                    applyFiltersAndRender()
                }
                .show()
        }

        root.findViewById<View>(R.id.btnThemeToggleHome)?.setOnClickListener {
            val mainAct = activity as? MainActivity
            if (mainAct != null) {
                mainAct.toggleAppTheme()
            } else {
                ThemeManager.toggleTheme(requireContext())
                activity?.recreate()
            }
        }

        root.findViewById<View>(R.id.btnSeeBannerHome)?.apply {
            isClickable = false
            isEnabled = false
            isFocusable = false
            setOnClickListener(null)
        }
        root.findViewById<View>(R.id.bannerPromoHome)?.setOnClickListener(null)

        root.findViewById<View>(R.id.btnCatPutri)?.setOnClickListener {
            selectedCategory = if (selectedCategory == catPutri) catAll else catPutri
            applyFiltersAndRender()
        }

        root.findViewById<View>(R.id.btnCatPutra)?.setOnClickListener {
            selectedCategory = if (selectedCategory == catPutra) catAll else catPutra
            applyFiltersAndRender()
        }

        root.findViewById<View>(R.id.btnCatExclusive)?.setOnClickListener {
            selectedCategory = if (selectedCategory == catEksklusif) catAll else catEksklusif
            applyFiltersAndRender()
        }

        root.findViewById<View>(R.id.btnCatNearest)?.setOnClickListener {
            openNearestKosInMap()
        }

        root.findViewById<TextView>(R.id.tvSeeAllCategoriesHome)?.setOnClickListener {
            resetAllFilters()
        }

        root.findViewById<TextView>(R.id.tvSeeAllFavHome)?.setOnClickListener {
            resetAllFilters()
        }

        root.findViewById<View>(R.id.cardPromoBottomHome)?.setOnClickListener {
            isPromoCheapActive = !isPromoCheapActive
            if (isPromoCheapActive) {
                selectedCategory = catAll
                maxPriceFilter = promoMaxPrice
            } else {
                resetAllFilters()
                return@setOnClickListener
            }
            updatePromoButtonState()
            applyFiltersAndRender()
            rvKosHome?.smoothScrollToPosition(0)
        }

        root.findViewById<View>(R.id.btnCekPromoBottomHome)?.setOnClickListener {
            root.findViewById<View>(R.id.cardPromoBottomHome)?.performClick()
        }

        root.findViewById<View>(R.id.fabAddKos)?.setOnClickListener {
            startActivity(Intent(requireContext(), FormKosActivity::class.java))
        }
    }

    private fun openNearestKosInMap() {
        val encoded = Uri.encode(getString(R.string.detail_check_map_hint))
        val geoUri = Uri.parse("geo:0,0?q=$encoded")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: ActivityNotFoundException) {
            try {
                val webUri = Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(requireContext(), getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updatePromoButtonState() {
        btnCekPromoBottomHome?.text = if (isPromoCheapActive) {
            getString(R.string.see_all)
        } else {
            getString(R.string.banner_subtitle)
        }
    }

    private fun resetAllFilters() {
        selectedCategory = getString(R.string.home_cat_all)
        maxPriceFilter = null
        isPromoCheapActive = false
        searchKeyword = ""
        etSearchHome?.setText("")
        updatePromoButtonState()
        applyFiltersAndRender()
    }

    private fun setupKosRealtimeListener() {
        rvKosHome?.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        kosListener?.remove()

        if (!isNetworkConnected() && allKosList.isEmpty()) {
            showHomeStateCard(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail),
                isError = true,
                actionLabel = getString(R.string.btn_retry),
                onAction = { setupKosRealtimeListener() }
            )
            return
        }

        hideHomeStateCard()
        setHomeLoading(true, getString(R.string.loading_default))

        if (allKosList.isEmpty()) {
            startNetworkTimeout {
                kosListener?.remove()
                if (allKosList.isEmpty()) {
                    showHomeStateCard(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_network_timeout_detail),
                        isError = true,
                        actionLabel = getString(R.string.btn_retry),
                        onAction = { setupKosRealtimeListener() }
                    )
                } else {
                    setHomeLoading(false)
                }
            }
        }

        kosListener = db.collection("kos_listings")
            .addSnapshotListener { snapshots, error ->
                if (!isAdded || view == null) return@addSnapshotListener
                cancelNetworkTimeout()
                setHomeLoading(false)

                if (error != null) {
                    if (allKosList.isEmpty()) {
                        showHomeStateCard(
                            title = getString(R.string.err_network_title),
                            detail = getString(R.string.err_network_offline_detail),
                            isError = true,
                            actionLabel = getString(R.string.btn_retry),
                            onAction = { setupKosRealtimeListener() }
                        )
                    } else {
                        Toast.makeText(requireContext(), getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    }
                    return@addSnapshotListener
                }

                allKosList = snapshots?.documents?.mapNotNull { doc ->
                    doc.toObject(KosItem::class.java)?.copy(id = doc.id)
                } ?: emptyList()

                applyFiltersAndRender()
            }
    }

    private fun getFilteredKos(): List<KosItem> {
        val catAll = getString(R.string.home_cat_all)
        val baseFiltered = allKosList.filter { item ->
            val matchCategory = when (selectedCategory) {
                catAll -> true
                else -> item.kosType.contains(selectedCategory, ignoreCase = true)
            }
            val matchQuery = if (searchKeyword.isBlank()) {
                true
            } else {
                val q = searchKeyword.lowercase(Locale.ROOT)
                item.kosName.lowercase(Locale.ROOT).contains(q) ||
                        item.address.lowercase(Locale.ROOT).contains(q) ||
                        item.distanceText.lowercase(Locale.ROOT).contains(q) ||
                        item.kosType.lowercase(Locale.ROOT).contains(q)
            }
            val matchPrice = maxPriceFilter == null || item.pricePerMonth <= (maxPriceFilter ?: Long.MAX_VALUE)
            matchCategory && matchQuery && matchPrice
        }

        return if (isPromoCheapActive) {
            baseFiltered.sortedBy { it.pricePerMonth }
        } else {
            baseFiltered
        }
    }

    private fun applyFiltersAndRender() {
        val catAll = getString(R.string.home_cat_all)
        val filtered = getFilteredKos()
        if (filtered.isEmpty()) {
            rvKosHome?.visibility = View.GONE
            val hasFilter = selectedCategory != catAll || maxPriceFilter != null ||
                    isPromoCheapActive || searchKeyword.isNotBlank()
            if (hasFilter) {
                showHomeStateCard(
                    title = getString(R.string.empty_search),
                    detail = getString(R.string.search_hint_home),
                    isError = false,
                    actionLabel = getString(R.string.see_all),
                    onAction = { resetAllFilters() }
                )
            } else {
                showHomeStateCard(
                    title = getString(R.string.empty_data_home),
                    detail = getString(R.string.home_subtitle),
                    isError = false,
                    actionLabel = getString(R.string.btn_retry),
                    onAction = { setupKosRealtimeListener() }
                )
            }
        } else {
            hideHomeStateCard()
            rvKosHome?.visibility = View.VISIBLE
            rvKosHome?.adapter = HomeKosAdapter(filtered)
        }
    }

    inner class HomeKosAdapter(private val items: List<KosItem>) :
        RecyclerView.Adapter<HomeKosAdapter.KosVH>() {

        inner class KosVH(val card: LinearLayout) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KosVH {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(ContextCompat.getColor(ctx, R.color.bg_card))
                elevation = 2f
                val pad = (8 * density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = RecyclerView.LayoutParams(
                    (166 * density).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (10 * density).toInt()
                }
            }
            return KosVH(card)
        }

        override fun onBindViewHolder(holder: KosVH, position: Int) {
            val item = items[position]
            val ctx = holder.card.context
            val density = ctx.resources.displayMetrics.density
            val uid = auth.currentUser?.uid.orEmpty()
            val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                maximumFractionDigits = 0
            }

            holder.card.removeAllViews()
            holder.card.setOnClickListener {
                ctx.startActivity(Intent(ctx, DetailKosActivity::class.java).apply {
                    putExtra("DOC_ID", item.id)
                })
            }

            val photoCard = CardView(ctx).apply {
                radius = 12 * density
                cardElevation = 0f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (104 * density).toInt()
                )
            }

            val photoBox = FrameLayout(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            val ivPhoto = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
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
            photoBox.addView(ivPhoto)

            val tvRating = TextView(ctx).apply {
                val defaultRating = ctx.getString(R.string.home_card_default_rating).toDoubleOrNull() ?: 4.7
                val ratingVal = if (item.rating > 0.0) item.rating else defaultRating
                text = ctx.getString(R.string.home_card_rating_format, ratingVal.toString())
                textSize = 9.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundColor(
                    if (isPromoCheapActive) Color.parseColor("#B83B33")
                    else Color.parseColor("#B3241B18")
                )
                setPadding(
                    (7 * density).toInt(),
                    (2 * density).toInt(),
                    (7 * density).toInt(),
                    (2 * density).toInt()
                )
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply {
                    val m = (6 * density).toInt()
                    setMargins(m, m, m, m)
                }
            }
            photoBox.addView(tvRating)

            val isFav = uid.isNotEmpty() && item.favoriteUserIds.contains(uid)
            val btnFav = ImageButton(ctx).apply {
                setBackgroundResource(R.drawable.bg_circle_white)
                setImageResource(
                    if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off
                )
                setColorFilter(Color.parseColor(if (isFav) "#D34334" else "#6D5F5A"))
                val size = (26 * density).toInt()
                layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply {
                    val m = (6 * density).toInt()
                    setMargins(m, m, m, m)
                }
                setOnClickListener {
                    if (uid.isEmpty() || item.id.isBlank()) return@setOnClickListener
                    if (!isNetworkConnected()) {
                        Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val op = if (isFav) FieldValue.arrayRemove(uid) else FieldValue.arrayUnion(uid)
                    db.collection("kos_listings").document(item.id).update("favoriteUserIds", op)
                        .addOnFailureListener {
                            Toast.makeText(ctx, ctx.getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                }
            }
            photoBox.addView(btnFav)

            val tvDist = TextView(ctx).apply {
                val distLabel = item.distanceText.ifBlank { ctx.getString(R.string.detail_check_map_hint) }
                text = ctx.getString(R.string.home_card_distance_format, distLabel)
                textSize = 9f
                maxLines = 1
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#B3241B18"))
                setPadding(
                    (7 * density).toInt(),
                    (2 * density).toInt(),
                    (7 * density).toInt(),
                    (2 * density).toInt()
                )
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.START
                ).apply {
                    val m = (6 * density).toInt()
                    setMargins(m, m, m, m)
                }
            }
            photoBox.addView(tvDist)
            photoCard.addView(photoBox)

            val tvName = TextView(ctx).apply {
                text = item.kosName
                textSize = 13f
                maxLines = 1
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (7 * density).toInt() }
            }

            val tvPrice = TextView(ctx).apply {
                text = rupiah.format(item.pricePerMonth)
                textSize = 12f
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(ctx, R.color.primary_terracotta))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * density).toInt() }
            }

            val facilityRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            }

            val rawFac = item.facilities.ifBlank { ctx.getString(R.string.hint_facilities) }
            val facTokens = rawFac.split(",").map { it.trim() }.filter { it.isNotEmpty() }.take(3)
            for (token in facTokens) {
                val chip = TextView(ctx).apply {
                    text = token
                    textSize = 9f
                    maxLines = 1
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.bg_input))
                    setPadding(
                        (5 * density).toInt(),
                        (2 * density).toInt(),
                        (5 * density).toInt(),
                        (2 * density).toInt()
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (4 * density).toInt() }
                }
                facilityRow.addView(chip)
            }

            holder.card.addView(photoCard)
            holder.card.addView(tvName)
            holder.card.addView(tvPrice)
            holder.card.addView(facilityRow)
        }

        override fun getItemCount(): Int = items.size
    }

    override fun onDestroyView() {
        cancelNetworkTimeout()
        super.onDestroyView()
        kosListener?.remove()
        notifBadgeListener?.let { PaymentDueNotifier.unregisterListener(it) }
        notifBadgeListener = null
        homeRootView = null
        tvGreetingHome = null
        etSearchHome = null
        btnCekPromoBottomHome = null
        progressHome = null
        tvEmptyHome = null
        rvKosHome = null
        tvHomeStatusLabel = null
        homeStateCard = null
        tvHomeStateTitle = null
        tvHomeStateDesc = null
        btnHomeStateAction = null
        homeStateCallback = null
    }
}