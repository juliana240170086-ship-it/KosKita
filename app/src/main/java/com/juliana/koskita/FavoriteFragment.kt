package com.juliana.koskita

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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.juliana.koskita.databinding.FragmentFavoriteBinding
import java.text.NumberFormat
import java.util.Locale

class FavoriteFragment : Fragment() {

    private var _binding: FragmentFavoriteBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore
    private lateinit var adapter: KosAdapter
    private var listener: ListenerRegistration? = null

    private var allFavList: List<KosItem> = emptyList()
    private var currentSortMode: Int = 0 // 0 = Semua, 1 = Termurah, 2 = Rating Tertinggi
    private var isErrorState: Boolean = false
    private var errorDetailText: String = ""

    private var favLoadingBox: LinearLayout? = null
    private var tvFavLoadingText: TextView? = null
    private var favErrorCard: LinearLayout? = null
    private var tvFavErrorTitle: TextView? = null
    private var tvFavErrorDesc: TextView? = null

    private val timeoutHandler = Handler(Looper.getMainLooper())
    private var activeTimeoutRunnable: Runnable? = null
    private var isRequestCompleted: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFavoriteBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        setupFavoriteStateViews()

        adapter = KosAdapter(
            items = emptyList(),
            onItemClick = { item ->
                val intent = Intent(requireContext(), DetailKosActivity::class.java)
                intent.putExtra("DOC_ID", item.id)
                startActivity(intent)
            },
            onFavoriteClick = { item ->
                val ctx = context ?: return@KosAdapter
                val uid = auth.currentUser?.uid ?: return@KosAdapter
                if (!isNetworkConnected()) {
                    Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                    return@KosAdapter
                }
                if (item.id.isNotEmpty()) {
                    db.collection("kos_listings").document(item.id)
                        .update("favoriteUserIds", FieldValue.arrayRemove(uid))
                        .addOnFailureListener {
                            Toast.makeText(ctx, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                }
            }
        )
        binding.rvFavoriteKos.layoutManager = LinearLayoutManager(requireContext())
        binding.rvFavoriteKos.adapter = adapter

        binding.btnExploreFromFavorite.setOnClickListener {
            if (isErrorState) {
                startFavoriteListener()
            } else {
                (activity as? MainActivity)?.openTab(R.id.nav_home)
            }
        }
        binding.btnSearchFromFavorite.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_search)
        }
        binding.btnAddMoreFavorite.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_home)
        }

        binding.btnSortFavDefault.setOnClickListener { applySort(0) }
        binding.btnSortFavCheapest.setOnClickListener { applySort(1) }
        binding.btnSortFavRating.setOnClickListener { applySort(2) }
        applySort(currentSortMode)

        startFavoriteListener()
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

    private fun setupFavoriteStateViews() {
        val ctx = context ?: return
        val b = _binding ?: return
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)
        val parentGroup = b.layoutEmptyFavorite.parent as? ViewGroup ?: return
        val emptyIdx = parentGroup.indexOfChild(b.layoutEmptyFavorite).coerceAtLeast(0)

        if (favLoadingBox == null) {
            val lBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = (18 * density).toInt()
                setPadding(pad, pad, pad, pad)
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val pb = ProgressBar(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (34 * density).toInt(),
                    (34 * density).toInt()
                )
            }

            val tvLoad = TextView(ctx).apply {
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
            parentGroup.addView(lBox, emptyIdx)
            favLoadingBox = lBox
            tvFavLoadingText = tvLoad
        }

        if (favErrorCard == null) {
            val eCard = LinearLayout(ctx).apply {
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

            val titleTv = TextView(ctx).apply {
                text = getString(R.string.err_network_title)
                textSize = 14f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.parseColor("#C62828"))
                gravity = Gravity.CENTER
            }

            val descTv = TextView(ctx).apply {
                textSize = 12f
                setTextColor(if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#5E524E"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            }

            val retryBtn = AppCompatButton(ctx).apply {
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
                    startFavoriteListener()
                }
            }

            eCard.addView(titleTv)
            eCard.addView(descTv)
            eCard.addView(retryBtn)

            parentGroup.addView(eCard, emptyIdx)
            favErrorCard = eCard
            tvFavErrorTitle = titleTv
            tvFavErrorDesc = descTv
        }
    }

    private fun setFavLoading(isLoading: Boolean, message: String = getString(R.string.loading_default)) {
        favLoadingBox?.visibility = if (isLoading) View.VISIBLE else View.GONE
        tvFavLoadingText?.text = message
    }

    private fun hideFavErrorCard() {
        isErrorState = false
        errorDetailText = ""
        favErrorCard?.visibility = View.GONE
    }

    private fun showFavError(title: String = getString(R.string.err_network_title), detail: String) {
        cancelNetworkTimeout()
        setFavLoading(false)
        val b = _binding ?: return
        isErrorState = true
        errorDetailText = detail
        b.layoutEmptyFavorite.visibility = View.GONE
        b.layoutFilledFavorite.visibility = View.GONE
        b.tvFavoriteCountBadge.text = title
        b.tvFavoriteCountBadge.setTextColor(Color.parseColor("#C62828"))
        tvFavErrorTitle?.text = title
        tvFavErrorDesc?.text = detail
        favErrorCard?.visibility = View.VISIBLE
        context?.let { Toast.makeText(it, title, Toast.LENGTH_SHORT).show() }
    }

    private fun startFavoriteListener() {
        val currentBinding = _binding ?: return
        listener?.remove()
        val uid = auth.currentUser?.uid.orEmpty()
        if (uid.isEmpty()) {
            hideFavErrorCard()
            setFavLoading(false)
            allFavList = emptyList()
            updateFavoriteUI()
            return
        }

        if (!isNetworkConnected() && allFavList.isEmpty()) {
            showFavError(
                title = getString(R.string.err_network_title),
                detail = getString(R.string.err_network_offline_detail)
            )
            return
        }

        hideFavErrorCard()
        currentBinding.layoutEmptyFavorite.visibility = View.GONE
        currentBinding.layoutFilledFavorite.visibility = View.GONE
        setFavLoading(true, getString(R.string.loading_default))

        if (allFavList.isEmpty()) {
            startNetworkTimeout {
                listener?.remove()
                if (allFavList.isEmpty()) {
                    showFavError(
                        title = getString(R.string.err_network_title),
                        detail = getString(R.string.err_network_timeout_detail)
                    )
                } else {
                    setFavLoading(false)
                }
            }
        }

        listener = db.collection("kos_listings")
            .whereArrayContains("favoriteUserIds", uid)
            .addSnapshotListener { snapshots, error ->
                if (_binding == null || !isAdded) return@addSnapshotListener
                cancelNetworkTimeout()
                setFavLoading(false)

                if (error != null) {
                    if (allFavList.isEmpty()) {
                        showFavError(
                            title = getString(R.string.err_network_title),
                            detail = getString(R.string.err_network_offline_detail)
                        )
                    } else {
                        context?.let {
                            Toast.makeText(it, getString(R.string.err_network_title), Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@addSnapshotListener
                }

                hideFavErrorCard()
                allFavList = snapshots?.documents?.mapNotNull { doc ->
                    doc.toObject(KosItem::class.java)?.copy(id = doc.id)
                } ?: emptyList()

                updateFavoriteUI()
            }
    }

    private fun applySort(mode: Int) {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        currentSortMode = mode
        val isNight = ThemeManager.isDarkMode(ctx)
        val inactiveTextColor = if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#241B18")

        val buttons = listOf(
            0 to currentBinding.btnSortFavDefault,
            1 to currentBinding.btnSortFavCheapest,
            2 to currentBinding.btnSortFavRating
        )
        for ((m, btn) in buttons) {
            if (m == mode) {
                btn.setBackgroundResource(R.drawable.bg_btn_terracotta)
                btn.setTextColor(Color.WHITE)
            } else {
                btn.setBackgroundResource(R.drawable.bg_card_white)
                btn.setTextColor(inactiveTextColor)
            }
        }
        updateFavoriteUI()
    }

    private fun updateFavoriteUI() {
        val currentBinding = _binding ?: return
        val ctx = context ?: return
        if (isErrorState) {
            currentBinding.tvFavoriteCountBadge.text = getString(R.string.err_network_title)
            currentBinding.layoutFilledFavorite.visibility = View.GONE
            currentBinding.layoutEmptyFavorite.visibility = View.GONE
            favErrorCard?.visibility = View.VISIBLE
            return
        }

        favErrorCard?.visibility = View.GONE
        currentBinding.tvFavoriteCountBadge.setTextColor(
            ContextCompat.getColor(ctx, R.color.primary_terracotta)
        )
        currentBinding.btnExploreFromFavorite.text = getString(R.string.btn_explore_kos)
        val isEmpty = allFavList.isEmpty()
        currentBinding.tvFavoriteCountBadge.text = getString(R.string.label_saved_count, allFavList.size)
        currentBinding.layoutEmptyFavorite.visibility = if (isEmpty) View.VISIBLE else View.GONE
        currentBinding.layoutFilledFavorite.visibility = if (isEmpty) View.GONE else View.VISIBLE

        if (!isEmpty) {
            val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
                maximumFractionDigits = 0
            }
            val lowest = allFavList.minOfOrNull { it.pricePerMonth } ?: 0L
            val highestStr = allFavList.maxOfOrNull { it.rating }?.toString()
                ?: getString(R.string.favorite_default_highest_rating)
            currentBinding.tvFavLowestPrice.text = rupiah.format(lowest)
            currentBinding.tvFavHighestRating.text = getString(
                R.string.favorite_highest_rating_format,
                highestStr
            )

            val displayed = when (currentSortMode) {
                1 -> allFavList.sortedBy { it.pricePerMonth }
                2 -> allFavList.sortedByDescending { it.rating }
                else -> allFavList
            }
            adapter.updateData(displayed)
        }
    }

    override fun onDestroyView() {
        cancelNetworkTimeout()
        super.onDestroyView()
        listener?.remove()
        listener = null
        favLoadingBox = null
        tvFavLoadingText = null
        favErrorCard = null
        tvFavErrorTitle = null
        tvFavErrorDesc = null
        _binding = null
    }
}