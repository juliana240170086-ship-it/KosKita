package com.juliana.koskita

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import java.text.NumberFormat
import java.util.Locale

class KosAdapter(
    private var items: List<KosItem>,
    private val onItemClick: (KosItem) -> Unit,
    private val onFavoriteClick: (KosItem) -> Unit
) : RecyclerView.Adapter<KosAdapter.KosViewHolder>() {

    inner class KosViewHolder(val rootCard: CardView) : RecyclerView.ViewHolder(rootCard)

    fun updateData(newItems: List<KosItem>) {
        items = newItems
        notifyDataSetChanged()
    }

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

    private fun openKosAddressInMap(ctx: Context, item: KosItem) {
        val queryParts = listOf(item.address, item.kosName, item.distanceText)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val searchQuery = queryParts.joinToString(", ").ifEmpty { ctx.getString(R.string.title_detail_kos) }
        val encodedQuery = Uri.encode(searchQuery)

        val latProp = runCatching {
            item::class.java.getMethod("getLatitude").invoke(item) as? Double
        }.getOrNull()
        val lngProp = runCatching {
            item::class.java.getMethod("getLongitude").invoke(item) as? Double
        }.getOrNull()

        val geoUri = if (latProp != null && lngProp != null && latProp != 0.0 && lngProp != 0.0) {
            Uri.parse("geo:$latProp,$lngProp?q=$latProp,$lngProp($encodedQuery)")
        } else {
            Uri.parse("geo:0,0?q=$encodedQuery")
        }

        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: ActivityNotFoundException) {
            try {
                val baseWebUrl = ctx.getString(R.string.adapter_maps_web_query_url)
                val webUri = Uri.parse("$baseWebUrl$encodedQuery")
                ctx.startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(ctx, ctx.getString(R.string.msg_map_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KosViewHolder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)

        val cardBg = if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF")
        val card = CardView(ctx).apply {
            radius = 16 * density
            cardElevation = 2 * density
            setCardBackgroundColor(cardBg)
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        return KosViewHolder(card)
    }

    override fun onBindViewHolder(holder: KosViewHolder, position: Int) {
        val item = items[position]
        val ctx = holder.rootCard.context
        val density = ctx.resources.displayMetrics.density
        val isNight = ThemeManager.isDarkMode(ctx)
        val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

        val defaultRating = ctx.getString(R.string.adapter_default_rating).toDoubleOrNull() ?: 4.7
        val baseReviewCount = ctx.getString(R.string.adapter_base_review_count).toIntOrNull() ?: 60
        val reviewStep = ctx.getString(R.string.adapter_review_step).toIntOrNull() ?: 23
        val reviewMod = (ctx.getString(R.string.adapter_review_mod).toIntOrNull() ?: 70).coerceAtLeast(1)

        val cardBg = if (isNight) Color.parseColor("#231D1B") else Color.parseColor("#FFFFFF")
        val textPrimary = if (isNight) Color.parseColor("#F7EFEA") else Color.parseColor("#241B18")
        val textSecondary = if (isNight) Color.parseColor("#C9B9B2") else Color.parseColor("#5E524E")
        val maroonColor = if (isNight) Color.parseColor("#E87464") else Color.parseColor("#8E2418")
        val badgeBgColor = if (isNight) Color.parseColor("#9E2A1E") else Color.parseColor("#8E2418")
        val chipBgColor = if (isNight) Color.parseColor("#33221E") else Color.parseColor("#FDECE6")
        val chipStrokeColor = if (isNight) Color.parseColor("#4D352F") else Color.parseColor("#F3D5CC")
        val statusBgColor = if (isNight) Color.parseColor("#1D3324") else Color.parseColor("#E6F6EC")
        val statusTextColor = if (isNight) Color.parseColor("#7CE09A") else Color.parseColor("#1E7E43")
        val circlePinBg = if (isNight) Color.parseColor("#2D2421") else Color.parseColor("#FFFFFF")

        val rupiah = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
            maximumFractionDigits = 0
        }

        holder.rootCard.setCardBackgroundColor(cardBg)
        holder.rootCard.removeAllViews()
        holder.rootCard.setOnClickListener { onItemClick(item) }

        val rowContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            val pad = (10 * density).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val photoCard = CardView(ctx).apply {
            radius = 12 * density
            cardElevation = 0f
            setCardBackgroundColor(if (isNight) Color.parseColor("#2D2421") else Color.parseColor("#F3EDE7"))
            layoutParams = LinearLayout.LayoutParams(
                (118 * density).toInt(),
                (152 * density).toInt()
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

        val badgeLabel = when {
            item.kosType.isNotBlank() -> item.kosType
            position == 0 -> ctx.getString(R.string.see_all)
            else -> ctx.getString(R.string.title_detail_kos)
        }
        val tvBadgeTopLeft = TextView(ctx).apply {
            text = "${ctx.getString(R.string.adapter_star_prefix)} $badgeLabel"
            textSize = 9.5f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = makeRoundedDrawable(density, 8f, badgeBgColor)
            setPadding(
                (7 * density).toInt(),
                (3 * density).toInt(),
                (8 * density).toInt(),
                (3 * density).toInt()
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
        photoBox.addView(tvBadgeTopLeft)

        val isFav = uid.isNotEmpty() && item.favoriteUserIds.contains(uid)
        val btnMapPin = ImageView(ctx).apply {
            contentDescription = ctx.getString(R.string.detail_check_map_hint)
            background = makeCircleDrawable(circlePinBg)
            setImageResource(
                if (isFav) android.R.drawable.ic_menu_mylocation else android.R.drawable.ic_menu_compass
            )
            setColorFilter(if (isFav) Color.parseColor("#D34334") else Color.parseColor("#5E524E"))
            val size = (28 * density).toInt()
            val padIcon = (6 * density).toInt()
            setPadding(padIcon, padIcon, padIcon, padIcon)
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply {
                val m = (6 * density).toInt()
                setMargins(m, m, m, m)
            }
            setOnClickListener {
                openKosAddressInMap(ctx, item)
            }
        }
        photoBox.addView(btnMapPin)

        val photoCountLabel = when {
            position % 3 == 0 -> ctx.getString(R.string.adapter_photo_count_mod3)
            position % 2 == 0 -> ctx.getString(R.string.adapter_photo_count_mod2)
            else -> ctx.getString(R.string.adapter_photo_count_default)
        }
        val tvPhotoCount = TextView(ctx).apply {
            text = "${ctx.getString(R.string.adapter_photo_prefix)} $photoCountLabel"
            textSize = 9.5f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = makeRoundedDrawable(density, 6f, Color.parseColor("#991E1614"))
            setPadding(
                (6 * density).toInt(),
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
        photoBox.addView(tvPhotoCount)
        photoCard.addView(photoBox)

        val infoColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = (11 * density).toInt()
            }
        }

        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val tvKosName = TextView(ctx).apply {
            text = item.kosName.ifBlank { ctx.getString(R.string.title_detail_kos) }
            textSize = 14.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        val tvChevron = TextView(ctx).apply {
            text = ctx.getString(R.string.adapter_chevron_symbol)
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (4 * density).toInt()
            }
        }

        titleRow.addView(tvKosName)
        titleRow.addView(tvChevron)
        infoColumn.addView(titleRow)

        val distLabel = item.distanceText.ifBlank { ctx.getString(R.string.detail_check_map_hint) }
        val tvLocation = TextView(ctx).apply {
            text = "${ctx.getString(R.string.adapter_pin_prefix)} $distLabel"
            textSize = 11f
            maxLines = 1
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (3 * density).toInt()
            }
        }
        infoColumn.addView(tvLocation)

        val ratingVal = if (item.rating > 0.0) item.rating else defaultRating
        val reviewCount = if (item.reviewCount > 0) item.reviewCount else baseReviewCount + ((position * reviewStep) % reviewMod)
        val tvRatingReview = TextView(ctx).apply {
            text = ctx.getString(R.string.detail_rating_format, ratingVal.toString(), reviewCount)
            textSize = 11f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }
        infoColumn.addView(tvRatingReview)

        val priceStatusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
        }

        val tvPrice = TextView(ctx).apply {
            text = rupiah.format(item.pricePerMonth)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(maroonColor)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }

        val tvStatus = TextView(ctx).apply {
            text = ctx.getString(R.string.status_available)
            textSize = 10f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(statusTextColor)
            background = makeRoundedDrawable(density, 6f, statusBgColor)
            setPadding(
                (7 * density).toInt(),
                (2 * density).toInt(),
                (7 * density).toInt(),
                (2 * density).toInt()
            )
        }

        priceStatusRow.addView(tvPrice)
        priceStatusRow.addView(tvStatus)
        infoColumn.addView(priceStatusRow)

        val facilityRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }

        val defaultList = ctx.getString(R.string.hint_facilities)
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val rawFac = item.facilities.ifBlank { defaultList.joinToString(", ") }
        val facList = rawFac.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .let { parsed ->
                (parsed + defaultList).distinct().take(4)
            }

        for (fac in facList) {
            val chipBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = makeRoundedDrawable(density, 8f, chipBgColor, chipStrokeColor, 1f)
                val hPad = (5 * density).toInt()
                val vPad = (5 * density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = (4 * density).toInt()
                }
            }

            val ivFac = ImageView(ctx).apply {
                setImageResource(
                    when {
                        fac.contains("Wi-Fi", true) || fac.contains("Wifi", true) -> android.R.drawable.ic_menu_share
                        fac.contains("AC", true) -> android.R.drawable.ic_menu_manage
                        fac.contains("Mandi", true) -> android.R.drawable.ic_menu_day
                        fac.contains("Parkir", true) -> android.R.drawable.ic_menu_directions
                        else -> android.R.drawable.ic_menu_info_details
                    }
                )
                setColorFilter(maroonColor)
                val iconSize = (13 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }

            val tvFac = TextView(ctx).apply {
                text = fac
                textSize = 8.5f
                maxLines = 1
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(textSecondary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }

            chipBox.addView(ivFac)
            chipBox.addView(tvFac)
            facilityRow.addView(chipBox)
        }

        infoColumn.addView(facilityRow)

        rowContainer.addView(photoCard)
        rowContainer.addView(infoColumn)
        holder.rootCard.addView(rowContainer)
    }

    override fun getItemCount(): Int = items.size
}