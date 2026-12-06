package com.pedromoviepr.app.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.pedromoviepr.app.R
import com.pedromoviepr.app.data.HistoryEntry
import com.pedromoviepr.app.data.ItemKind
import com.pedromoviepr.app.data.MediaEntry
import com.pedromoviepr.app.data.Source
import com.pedromoviepr.app.data.SourceType

private fun ImageView.loadLogo(url: String?, kind: ItemKind) {
    scaleType = if (kind == ItemKind.LIVE) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
    val fallback = if (kind == ItemKind.LIVE) R.drawable.ic_tv else R.drawable.ic_movie
    if (url.isNullOrBlank()) {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setImageResource(fallback)
    } else {
        load(url) {
            crossfade(true)
            placeholder(fallback)
            error(fallback)
        }
    }
}

class CardHolder(v: View) : RecyclerView.ViewHolder(v) {
    val box: View = v.findViewById(R.id.imageBox)
    val image: ImageView = v.findViewById(R.id.image)
    val progress: ProgressBar = v.findViewById(R.id.progress)
    val title: TextView = v.findViewById(R.id.title)
    val sub: TextView = v.findViewById(R.id.sub)
}

/** Tarjetas del catálogo (canales, películas, series, episodios). */
class MediaAdapter(
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<MediaEntry> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    /** Sección de canales en vivo: logos anchos; si no, pósters verticales. */
    var liveMode = false

    /** Ancho de cada columna en px (lo calcula la pantalla según su ancho). */
    var cardWidth = 0
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        CardHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: CardHolder, position: Int) {
        val item = items[position]
        val d = h.itemView.resources.displayMetrics.density
        // Misma altura para toda la sección: póster 2:3 o logo 16:10
        val inner = if (cardWidth > 0) cardWidth - (24 * d).toInt() else (130 * d).toInt()
        h.box.layoutParams.height = if (liveMode) (inner * 0.62f).toInt() else (inner * 1.5f).toInt()
        h.box.requestLayout()
        h.image.loadLogo(item.logo, item.kind)
        h.title.text = item.title
        h.title.maxLines = 1
        h.title.ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
        h.title.marqueeRepeatLimit = -1
        h.title.isSingleLine = true
        h.itemView.setOnFocusChangeListener { v, has ->
            h.title.isSelected = has   // en TV el título largo corre al enfocarlo
            v.animate().scaleX(if (has) 1.07f else 1f).scaleY(if (has) 1.07f else 1f).translationZ(if (has) 8 * d else 0f).setDuration(140).start()
        }
        h.sub.text = when (item.kind) {
            ItemKind.SERIES -> "Serie"
            ItemKind.EPISODE -> item.group
            else -> ""
        }
        h.sub.visibility = if (h.sub.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        h.progress.visibility = View.GONE
        h.itemView.setOnClickListener { onClick(h.bindingAdapterPosition) }
    }
}

/** Fila horizontal de «Continuar viendo». */
class HistoryAdapter(
    private val onClick: (HistoryEntry) -> Unit,
    private val onLong: (HistoryEntry) -> Unit,
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<HistoryEntry> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false)
        v.layoutParams.width = (190 * parent.resources.displayMetrics.density).toInt()
        return CardHolder(v)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: CardHolder, position: Int) {
        val e = items[position]
        h.box.layoutParams.height = (105 * h.itemView.resources.displayMetrics.density).toInt()
        h.box.requestLayout()
        h.image.loadLogo(e.item.logo, e.item.kind)
        h.title.text = e.item.title
        h.sub.visibility = View.VISIBLE
        h.sub.text = when {
            e.item.kind == ItemKind.LIVE -> "En vivo · ${e.item.group}"
            e.position == 0L -> "Siguiente · ${e.item.group}"
            else -> "Quedan ${((e.duration - e.position) / 60000).coerceAtLeast(1)} min"
        }
        if (e.duration > 0 && e.position > 0) {
            h.progress.visibility = View.VISIBLE
            h.progress.progress = (e.progress * 1000).toInt()
        } else {
            h.progress.visibility = View.GONE
        }
        h.itemView.setOnClickListener { onClick(e) }
        h.itemView.setOnLongClickListener { onLong(e); true }
    }
}

class SourceAdapter(
    private val onClick: (Source) -> Unit,
    private val onLong: (Source) -> Unit,
) : RecyclerView.Adapter<SourceAdapter.H>() {
    class H(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.name)
        val detail: TextView = v.findViewById(R.id.detail)
        val star: TextView = v.findViewById(R.id.star)
    }

    var items: List<Source> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        H(LayoutInflater.from(parent.context).inflate(R.layout.item_source, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: H, position: Int) {
        val s = items[position]
        h.name.text = s.name
        val type = when (s.type) {
            SourceType.XTREAM -> "Xtream"
            SourceType.M3U -> "M3U"
        }
        // Tipo en color: M3U celeste, Xtream dorado
        val color = if (s.type == SourceType.XTREAM) 0xFFFFC857.toInt() else 0xFF4FD1FF.toInt()
        h.detail.text = android.text.SpannableStringBuilder().apply {
            append(type, android.text.style.ForegroundColorSpan(color), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" · ${s.plays} reproducciones")
        }
        h.star.visibility = if (s.favorite) View.VISIBLE else View.GONE
        h.itemView.setOnClickListener { onClick(s) }
        h.itemView.setOnLongClickListener { onLong(s); true }
    }
}

class CategoryAdapter(
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<CategoryAdapter.H>() {
    class H(val text: TextView) : RecyclerView.ViewHolder(text)

    var items: List<String> = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    var selected = 0
        @SuppressLint("NotifyDataSetChanged")
        set(value) { field = value; notifyDataSetChanged() }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        H(LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false) as TextView)

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: H, position: Int) {
        h.text.text = items[position]
        h.text.isSelected = position == selected
        h.text.setOnClickListener { onClick(h.bindingAdapterPosition) }
    }
}
