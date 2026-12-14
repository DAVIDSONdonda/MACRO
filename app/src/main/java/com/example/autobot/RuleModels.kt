package com.example.autobot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

class RuleListAdapter(
    private val context: Context
) : BaseAdapter() {

    private data class ViewHolder(
        val imageView: ImageView,
        val detailsView: TextView,
        var boundPath: String? = null
    )

    private var rules: List<DetectionRule> = emptyList()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbnailExecutor = Executors.newFixedThreadPool(2)
    private val thumbnailCache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    fun replaceRules(newRules: List<DetectionRule>) {
        rules = newRules
        notifyDataSetChanged()
    }

    fun dispose() {
        thumbnailExecutor.shutdownNow()
        thumbnailCache.evictAll()
    }

    override fun getCount(): Int = rules.size

    override fun getItem(position: Int): DetectionRule = rules[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row: View
        val holder: ViewHolder
        if (convertView == null) {
            row = LayoutInflater.from(context).inflate(R.layout.item_detection_rule, parent, false)
            holder = ViewHolder(
                imageView = row.findViewById(R.id.ivRuleImage),
                detailsView = row.findViewById(R.id.tvRuleDetails)
            )
            row.tag = holder
        } else {
            row = convertView
            holder = row.tag as ViewHolder
        }

        val rule = getItem(position)
        val path = rule.templatePath
        holder.boundPath = path
        holder.imageView.contentDescription = "Image modèle de la règle ${position + 1}"
        holder.detailsView.text = buildString {
            append("Règle ${position + 1}\n")
            append("Zone : ${rule.zone.left}, ${rule.zone.top}, ")
            append("${rule.zone.width} × ${rule.zone.height}\n")
            append("Seuil : ${(rule.threshold * 100).toInt()} %")
        }

        val cached = thumbnailCache.get(path)
        if (cached != null) {
            holder.imageView.setImageBitmap(cached)
        } else {
            holder.imageView.setImageResource(android.R.drawable.ic_menu_gallery)
            thumbnailExecutor.execute {
                val thumbnail = decodeThumbnail(path)
                if (thumbnail != null) {
                    thumbnailCache.put(path, thumbnail)
                    mainHandler.post {
                        if (holder.boundPath == path) {
                            holder.imageView.setImageBitmap(thumbnail)
                        }
                    }
                }
            }
        }
        return row
    }

    private fun decodeThumbnail(path: String): Bitmap? {
        if (!File(path).exists()) return null
        return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = 4 }
        )
    }
}
