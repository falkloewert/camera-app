package de.falkloewert.cameraapp.v2.sweep

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Full-screen gallery overlay for the sweeps kept in the app's private storage. Shows thumbnails newest first, numbered
 * like the exported list (oldest = #01), and opens a picture full screen with pinch zoom and panning.
 */
internal class SweepGallery(
    private val activity: Activity,
    private val filesDir: File,
) {
    val root = FrameLayout(activity).apply {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
    }

    private val density = activity.resources.displayMetrics.density
    private val workers = Executors.newSingleThreadExecutor()
    private val rebuildWorker = Executors.newSingleThreadExecutor()
    private val list = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(4), dp(12), dp(16))
    }
    private val count = TextView(activity).apply {
        setTextColor(Color.rgb(180, 180, 180))
        textSize = 13f
    }
    private val detailTitle = TextView(activity).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        maxLines = 1
        setPadding(dp(8), 0, dp(8), 0)
    }
    private val detailNotice = TextView(activity).apply {
        setTextColor(Color.rgb(200, 200, 200))
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(12), dp(16), dp(12))
        visibility = View.GONE
    }
    private val detailView = SweepView(activity)
    private val fullButton = Button(activity).apply {
        text = "Full res"
        textSize = 14f
        setOnClickListener { rebuildCurrent() }
    }
    private val listPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(bar("Sweeps", count, "Back") { back() })
        addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    private val detailPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(bar("", detailTitle, "Gallery", fullButton) { showList() })
        addView(detailNotice)
        addView(detailView, LinearLayout.LayoutParams(-1, 0, 1f))
    }
    private var entries = emptyList<SweepEntry>()
    private var showingDetail = false
    private var token = 0
    private var currentNumber = 0
    private var currentEntry: SweepEntry? = null
    private var rebuilding = false

    init {
        // The sweep activity draws behind the status bar; keep the top bar clear of it.
        val top = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }?.let(activity.resources::getDimensionPixelSize) ?: 0
        root.setPadding(0, top, 0, 0)
        root.addView(listPanel, FrameLayout.LayoutParams(-1, -1))
        root.addView(detailPanel, FrameLayout.LayoutParams(-1, -1))
        detailPanel.visibility = View.GONE
    }

    val isOpen get() = root.visibility == View.VISIBLE

    fun open() {
        token++
        showingDetail = false
        detailView.result = null
        detailPanel.visibility = View.GONE
        listPanel.visibility = View.VISIBLE
        refresh()
        root.visibility = View.VISIBLE
        root.bringToFront()
    }

    fun close() {
        token++
        detailView.result = null
        showingDetail = false
        root.visibility = View.GONE
    }

    /** Back: first leave the opened picture, then the gallery. Returns whether it was handled. */
    fun back(): Boolean {
        if (!isOpen) return false
        if (showingDetail) {
            showList()
        } else {
            close()
        }
        return true
    }

    fun dispose() {
        workers.shutdownNow()
        rebuildWorker.shutdownNow()
    }

    private fun showList() {
        token++
        showingDetail = false
        detailView.result = null
        detailPanel.visibility = View.GONE
        listPanel.visibility = View.VISIBLE
        refresh()
    }

    private fun refresh() {
        entries = loadSweeps(filesDir)
        count.text = if (entries.size == 1) "1 recording" else "${entries.size} recordings"
        list.removeAllViews()
        if (entries.isEmpty()) {
            list.addView(TextView(activity).apply {
                text = "No sweeps kept yet."
                setTextColor(Color.rgb(180, 180, 180))
                textSize = 16f
                setPadding(dp(4), dp(24), dp(4), 0)
            })
            return
        }
        for (index in entries.indices.reversed()) {
            val number = index + 1
            list.addView(row(number, entries[index]))
        }
    }

    private fun row(number: Int, entry: SweepEntry): View {
        val label = TextView(activity).apply {
            text = String.format(Locale.US, "#%02d · %s", number, sweepTime(entry.stampMs))
            setTextColor(Color.WHITE)
            textSize = 15f
        }
        val photos = TextView(activity).apply {
            text = sweepPhotos(entry.photos) + if (entry.full != null) " · full res" else ""
            setTextColor(Color.rgb(180, 180, 180))
            textSize = 14f
            setPadding(0, dp(4), 0, 0)
        }
        val picture = ImageView(activity).apply {
            setBackgroundColor(Color.rgb(20, 20, 20))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val box = FrameLayout(activity).apply {
            addView(picture, FrameLayout.LayoutParams(-1, -1))
            val result = entry.picture
            if (result == null) {
                addView(TextView(activity).apply {
                    text = "No finished\npicture"
                    setTextColor(Color.rgb(160, 160, 160))
                    textSize = 12f
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            } else {
                load(result, 400) { bitmap -> if (bitmap != null) picture.setImageBitmap(bitmap) }
            }
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(box, LinearLayout.LayoutParams(dp(152), dp(96)).apply { marginEnd = dp(14) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label)
                addView(photos)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            isClickable = true
            isFocusable = true
            setOnClickListener { showDetail(number, entry) }
        }
    }

    private fun showDetail(number: Int, entry: SweepEntry) {
        token++
        showingDetail = true
        currentNumber = number
        currentEntry = entry
        detailView.result = null
        detailNotice.visibility = View.GONE
        detailTitle.text = String.format(
            Locale.US, "#%02d · %s · %s%s",
            number, sweepTime(entry.stampMs), sweepPhotos(entry.photos), if (entry.full != null) " · full res" else "",
        )
        fullButton.isEnabled = !rebuilding
        listPanel.visibility = View.GONE
        detailPanel.visibility = View.VISIBLE
        val result = entry.picture
        if (result == null) {
            detailNotice.text = "No finished picture yet.\nThe photos are still stored in the app."
            detailNotice.visibility = View.VISIBLE
            return
        }
        val wanted = token
        load(result, 8192) { bitmap ->
            if (wanted != token || !showingDetail) return@load
            if (bitmap == null) {
                detailNotice.text = "Could not open the picture."
                detailNotice.visibility = View.VISIBLE
            } else {
                detailView.result = bitmap
            }
        }
    }

    private fun rebuildCurrent() {
        if (rebuilding) return
        val entry = currentEntry ?: return
        val number = currentNumber
        val wanted = token
        rebuilding = true
        fullButton.isEnabled = false
        detailView.result = null
        detailNotice.text = "Rebuilding full resolution…"
        detailNotice.visibility = View.VISIBLE
        rebuildWorker.execute {
            val made = try {
                val full = SweepFull.rebuild(entry.dir) { done, total ->
                    activity.runOnUiThread {
                        if (wanted == token && showingDetail && rebuilding) {
                            detailNotice.text = "Rebuilding full resolution… $done/$total"
                        }
                    }
                }
                val target = File(entry.dir, "result-full.jpg")
                val tmp = File(entry.dir, "result-full.tmp.jpg")
                tmp.outputStream().use { out -> full.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.delete()
                        error("Could not save full resolution")
                    }
                }
                full
            } catch (e: Exception) {
                Log.w("Sweep", "full resolution rebuild failed", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w("Sweep", "full resolution rebuild ran out of memory", e)
                null
            }
            activity.runOnUiThread {
                rebuilding = false
                fullButton.isEnabled = true
                if (wanted != token || !showingDetail) {
                    made?.recycle()
                    return@runOnUiThread
                }
                if (made == null) {
                    detailNotice.text = "Full resolution failed"
                    detailNotice.visibility = View.VISIBLE
                } else {
                    detailNotice.visibility = View.GONE
                    detailView.result = made
                    detailTitle.text = String.format(
                        Locale.US, "#%02d · %s · %s · full res",
                        number, sweepTime(entry.stampMs), sweepPhotos(entry.photos),
                    )
                    currentEntry = entry.copy(full = File(entry.dir, "result-full.jpg"))
                }
            }
        }
    }

    private fun load(file: File, maxSide: Int, done: (Bitmap?) -> Unit) {
        workers.execute {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
            val bitmap = try {
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            } catch (_: OutOfMemoryError) {
                null
            }
            activity.runOnUiThread { done(bitmap) }
        }
    }

    private fun bar(title: String, info: TextView, backLabel: String, extra: View? = null, onBack: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            addView(Button(activity).apply {
                text = backLabel
                textSize = 15f
                setOnClickListener { onBack() }
            })
            if (title.isNotEmpty()) {
                addView(TextView(activity).apply {
                    text = title
                    setTextColor(Color.WHITE)
                    textSize = 18f
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            }
            addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(8)
                gravity = Gravity.END
            })
            if (extra != null) addView(extra, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }

    private fun dp(value: Int) = (value * density + 0.5f).toInt()
}
