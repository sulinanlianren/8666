package com.shadiao.manager.browser

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import android.widget.ImageView
import android.widget.TextView
import com.shadiao.manager.R
import com.shadiao.manager.settings.ListDensity
import com.shadiao.manager.ui.MtDialogs
import java.io.File
import java.util.concurrent.Executors

class PaneAdapter(
    private val context: Context,
    private val fsManager: DualPaneFsManager
) : RecyclerView.Adapter<PaneAdapter.PaneViewHolder>() {

    private var items: List<PaneItem> = emptyList()
    var listDensity: ListDensity = ListDensity.SMALL
    var maxNameLines: Int = 2
    var datePattern: String = "yy-MM-dd HH:mm"
    var isDarkMode: Boolean = false
    var selectionMode: Boolean = false
    val selectedPaths = linkedSetOf<String>()
    var highlightedPath: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val iconExecutor = Executors.newFixedThreadPool(2)
    private val apkIconCache = LruCache<String, Drawable>(64)
    private val thumbCache = LruCache<String, Bitmap>(128)

    var onItemClick: ((Int) -> Unit)? = null
    var onItemLongClick: ((Int) -> Unit)? = null
    var blockLongPress: Boolean = false

    class PaneViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val iconView: ImageView = view.findViewById(R.id.rowIcon)
        val nameView: TextView = view.findViewById(R.id.rowName)
        val subView: TextView = view.findViewById(R.id.rowSub)
    }

    fun submitList(newItems: List<PaneItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    fun getItem(position: Int): PaneItem = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PaneViewHolder {
        val view = LayoutInflater.from(context).inflate(R.layout.item_pane_row, parent, false)
        return PaneViewHolder(view)
    }

    override fun onBindViewHolder(holder: PaneViewHolder, position: Int) {
        val view = holder.itemView
        val item = items[position]
        val iconView = holder.iconView
        val nameView = holder.nameView
        val subView = holder.subView
        view.setOnClickListener {
            val pos = holder.adapterPosition
            if (pos != RecyclerView.NO_POSITION) onItemClick?.invoke(pos)
        }
        view.setOnLongClickListener {
            if (blockLongPress) return@setOnLongClickListener true
            val pos = holder.adapterPosition
            if (pos != RecyclerView.NO_POSITION) onItemLongClick?.invoke(pos)
            true
        }

        val density = context.resources.displayMetrics.density
        val padV = when (listDensity) {
            ListDensity.SMALL -> (6 * density).toInt()
            ListDensity.MEDIUM -> (9 * density).toInt()
            ListDensity.LARGE -> (12 * density).toInt()
        }
        val padH = (8 * density).toInt()
        view.setPadding(padH, padV, padH, padV)

        nameView.maxLines = maxNameLines
        nameView.textSize = when (listDensity) {
            ListDensity.SMALL -> 13.5f
            ListDensity.MEDIUM -> 14.5f
            ListDensity.LARGE -> 16f
        }
        nameView.text = item.name
        iconView.tag = item.path

        when {
            item.isParentLink || item.isDirectory -> {
                iconView.scaleType = ImageView.ScaleType.FIT_CENTER
                iconView.setImageResource(R.drawable.ic_mt_folder)
                val ts = fsManager.formatTimestamp(item.lastModifiedMs, datePattern)
                if (ts.isEmpty()) {
                    subView.visibility = View.GONE
                } else {
                    subView.visibility = View.VISIBLE
                    subView.text = ts
                }
            }
            item.isApkFile -> {
                iconView.scaleType = ImageView.ScaleType.FIT_CENTER
                val cached = apkIconCache.get(item.path)
                if (cached != null) {
                    iconView.setImageDrawable(cached)
                } else {
                    iconView.setImageResource(R.drawable.ic_mt_apk)
                    loadApkIconAsync(item.path, iconView)
                }
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
            item.apkEntryType == EntryType.DEX -> {
                iconView.setImageResource(R.drawable.ic_mt_dex)
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
            item.apkEntryType == EntryType.XML -> {
                iconView.setImageResource(R.drawable.ic_mt_xml)
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
            item.apkEntryType == EntryType.ARSC -> {
                iconView.setImageResource(R.drawable.ic_mt_arsc)
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
            !item.path.contains("!/") && item.apkEntryType == null &&
                (FileTypeDetector.isImage(item.name) || FileTypeDetector.isVideo(item.name)) -> {
                val cachedThumb = thumbCache.get(item.path)
                if (cachedThumb != null) {
                    iconView.scaleType = ImageView.ScaleType.CENTER_CROP
                    iconView.setImageBitmap(cachedThumb)
                } else {
                    iconView.scaleType = ImageView.ScaleType.FIT_CENTER
                    iconView.setImageResource(R.drawable.ic_mt_file)
                    loadMediaThumbAsync(item.path, isVideo = FileTypeDetector.isVideo(item.name), targetView = iconView)
                }
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
            else -> {
                iconView.scaleType = ImageView.ScaleType.FIT_CENTER
                val lowerName = item.name.lowercase(java.util.Locale.ROOT)
                when {
                    lowerName.endsWith(".xml") -> iconView.setImageResource(R.drawable.ic_mt_xml)
                    lowerName.endsWith(".html") || lowerName.endsWith(".htm") -> iconView.setImageResource(R.drawable.ic_mt_html)
                    lowerName.endsWith(".md") || lowerName.endsWith(".markdown") -> iconView.setImageResource(R.drawable.ic_mt_md)
                    lowerName.endsWith(".pdf") -> iconView.setImageResource(R.drawable.ic_mt_pdf)
                    lowerName.endsWith(".dex") -> iconView.setImageResource(R.drawable.ic_mt_dex)
                    lowerName.endsWith(".arsc") -> iconView.setImageResource(R.drawable.ic_mt_arsc)
                    FileTypeDetector.detect(item.name) == BuiltInFileKind.AUDIO -> iconView.setImageResource(R.drawable.ic_mt_audio)
                    FileTypeDetector.detect(item.name) == BuiltInFileKind.ARCHIVE -> iconView.setImageResource(R.drawable.ic_mt_archive)
                    FileTypeDetector.detect(item.name) == BuiltInFileKind.TEXT_CODE ||
                        FileTypeDetector.detect(item.name) == BuiltInFileKind.CSV -> iconView.setImageResource(R.drawable.ic_mt_code)
                    else -> iconView.setImageResource(R.drawable.ic_mt_file)
                }
                subView.visibility = View.VISIBLE
                subView.text = buildSub(item)
            }
        }

        val canSelect = selectionMode && !item.isParentLink
        val isSelected = canSelect && item.path in selectedPaths
        val isHighlighted = !isSelected && highlightedPath != null && !item.isParentLink && item.path == highlightedPath
        if (isSelected) {
            view.setBackgroundColor(Color.parseColor(if (isDarkMode) "#263A52" else "#DCEBFF"))
        } else if (isHighlighted) {
            view.setBackgroundColor(Color.parseColor(if (isDarkMode) "#3D3214" else "#FFF3CD"))
        } else {
            view.setBackgroundColor(Color.TRANSPARENT)
        }

        if (isDarkMode) {
            nameView.setTextColor(Color.parseColor(when {
                isSelected -> "#80CBC4"
                isHighlighted -> "#FFD54F"
                else -> "#E6E9EF"
            }))
            subView.setTextColor(Color.parseColor("#9AA4B2"))
        } else {
            nameView.setTextColor(Color.parseColor(when {
                isSelected -> "#1565C0"
                isHighlighted -> "#B26A00"
                else -> "#212121"
            }))
            subView.setTextColor(Color.parseColor("#757575"))
        }
    }

    private fun loadMediaThumbAsync(path: String, isVideo: Boolean, targetView: ImageView) {
        iconExecutor.execute {
            val file = File(path)
            if (!file.exists() || !file.canRead()) return@execute
            val bmp = runCatching {
                if (isVideo) {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(path)
                        val frame = mmr.getFrameAtTime(0) ?: return@runCatching null
                        val maxSide = 128
                        val scale = maxSide.toFloat() / maxOf(frame.width, frame.height).coerceAtLeast(1)
                        if (scale < 1f) {
                            Bitmap.createScaledBitmap(
                                frame,
                                (frame.width * scale).toInt().coerceAtLeast(1),
                                (frame.height * scale).toInt().coerceAtLeast(1),
                                true
                            ).also { if (it !== frame) frame.recycle() }
                        } else frame
                    } finally {
                        runCatching { mmr.release() }
                    }
                } else {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, opts)
                    val maxDim = maxOf(opts.outWidth, opts.outHeight)
                    var sample = 1
                    while (maxDim / sample > 160) sample *= 2
                    val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    BitmapFactory.decodeFile(path, decOpts)
                }
            }.getOrNull() ?: return@execute
            thumbCache.put(path, bmp)
            mainHandler.post {
                if (targetView.tag == path) {
                    targetView.scaleType = ImageView.ScaleType.CENTER_CROP
                    targetView.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun loadApkIconAsync(path: String, targetView: ImageView) {
        iconExecutor.execute {
            val file = File(path)
            if (!file.exists()) return@execute
            val drawable = MtDialogs.loadApkIcon(context, file) ?: return@execute
            apkIconCache.put(path, drawable)
            mainHandler.post {
                if (targetView.tag == path) {
                    targetView.setImageDrawable(drawable)
                }
            }
        }
    }

    private fun buildSub(item: PaneItem): String {
        val ts = fsManager.formatTimestamp(item.lastModifiedMs, datePattern)
        val sz = fsManager.formatSize(item.sizeBytes)
        return if (ts.isNotEmpty()) "$ts  $sz" else sz
    }
}
