package com.proscreenrecord.app

import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

class GalleryAdapter(private val ctx: Context, private val actions: Actions) :
    RecyclerView.Adapter<GalleryAdapter.VH>() {

    interface Actions {
        fun play(f: File)
        fun save(f: File)
        fun share(f: File)
        fun rename(f: File)
        fun delete(f: File)
    }

    private data class Meta(val thumb: Bitmap?, val durMs: Long)

    private var items: List<File> = emptyList()
    private var saved: Set<String> = emptySet()
    private val cache = LruCache<String, Meta>(80)
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun submit(files: List<File>, savedNames: Set<String>) {
        items = files; saved = savedNames
        notifyDataSetChanged()
    }

    fun shutdown() = pool.shutdownNow()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val name: TextView = v.findViewById(R.id.name)
        val meta: TextView = v.findViewById(R.id.meta)
        val onPhone: TextView = v.findViewById(R.id.onPhone)
        val save: ImageButton = v.findViewById(R.id.btnSave)
        val share: ImageButton = v.findViewById(R.id.btnShare)
        val more: ImageButton = v.findViewById(R.id.btnMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false))

    override fun getItemCount() = items.size

    private fun key(f: File) = f.path + ":" + f.lastModified()

    override fun onBindViewHolder(h: VH, pos: Int) {
        val f = items[pos]
        val k = key(f)
        h.itemView.tag = k
        h.name.text = f.name.removeSuffix(".mp4")
        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.lastModified()))
        val size = Store.sizeText(f.length())

        val isSaved = saved.contains(f.name)
        h.onPhone.visibility = if (isSaved) View.VISIBLE else View.GONE
        h.onPhone.text = "✓ " + T.t("on_phone")
        h.save.alpha = if (isSaved) 0.4f else 1f

        h.save.contentDescription = T.t("saved_phone")
        h.share.contentDescription = T.t("share")

        val m = cache.get(k)
        if (m != null) {
            h.thumb.setImageBitmap(m.thumb)
            h.meta.text = "${RecState.fmt(m.durMs)} · $size · $date"
        } else {
            h.thumb.setImageDrawable(null)
            h.meta.text = "$size · $date"
            pool.execute {
                val thumb = try { ThumbnailUtils.createVideoThumbnail(f, Size(180, 320), null) } catch (e: Exception) { null }
                val meta = Meta(thumb, Store.durationMs(f))
                cache.put(k, meta)
                main.post {
                    if (h.itemView.tag == k) {
                        h.thumb.setImageBitmap(meta.thumb)
                        h.meta.text = "${RecState.fmt(meta.durMs)} · $size · $date"
                    }
                }
            }
        }

        h.itemView.setOnClickListener { actions.play(f) }
        h.thumb.setOnClickListener { actions.play(f) }
        h.save.setOnClickListener { actions.save(f) }
        h.share.setOnClickListener { actions.share(f) }
        h.more.setOnClickListener { v ->
            PopupMenu(ctx, v).apply {
                menu.add(0, 1, 0, T.t("rename"))
                menu.add(0, 2, 1, T.t("delete"))
                setOnMenuItemClickListener {
                    if (it.itemId == 1) actions.rename(f) else actions.delete(f)
                    true
                }
                show()
            }
        }
    }
}
