package com.sajad2000.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.sajad2000.START"
        const val ACTION_STOP = "com.sajad2000.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val CHANNEL = "sajad_capture"
        private const val NOTIFICATION_ID = 2000
    }

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var worker: Handler? = null
    private var thread: HandlerThread? = null
    private var overlay: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var lastValue = ""
    private var pendingValue = ""
    private var pendingCount = 0
    private var missingCount = 0
    private var savedCurrentDisplay = false
    private var lastOcrPreview = ""
    private val busy = AtomicBoolean(false)
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val numberPattern = Pattern.compile("(?<![0-9])([0-9]{1,5}(?:[.,]\\s*[0-9]{1,4})?)\\s*[xX×](?![a-zA-Z])", Pattern.CASE_INSENSITIVE)
    private val historyNumberPattern = Pattern.compile("(?<![0-9.])([0-9]{1,5}[.,][0-9]{1,4})(?![0-9.])")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START) {
            createNotificationChannel()
            val notification = Notification.Builder(this, CHANNEL)
                .setContentTitle("SAJAD 2000")
                .setContentText("خواندن ضریب با OCR فعال است")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true).build()
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(NOTIFICATION_ID, notification)
            val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
            if (data != null && projection == null) startCapture(code, data)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        if (Settings.canDrawOverlays(this)) showOverlay()
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopCapture(); stopSelf() }
        }, Handler(mainLooper))
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        thread = HandlerThread("SajadOCR").also { it.start() }
        worker = Handler(thread!!.looper)
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            if (!busy.compareAndSet(false, true)) { image.close(); return@setOnImageAvailableListener }
            processImage(image)
        }, worker)
        display = projection?.createVirtualDisplay(
            "SAJAD2000-Capture", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, worker
        )
    }

    private fun showOverlay() {
        if (overlay != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val label = TextView(this).apply {
            text = "SAJAD 2000\nدر انتظار ضریب..."
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            setPadding(22, 14, 22, 14)
            setBackgroundColor(Color.rgb(20, 35, 55))
            elevation = 12f
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 20; y = 140 }
        label.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x; startY = params.y
                        touchX = event.rawX; touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = startX + (event.rawX - touchX).toInt()
                        params.y = startY + (event.rawY - touchY).toInt()
                        try { wm.updateViewLayout(label, params) } catch (_: Exception) {}
                        return true
                    }
                }
                return true
            }
        })
        try {
            wm.addView(label, params)
            overlay = label
            overlayParams = params
        } catch (_: Exception) { overlay = null }
    }

    private fun estimateFromHistory(): Pair<String, Int> {
        val prefs = getSharedPreferences("sajad_history", MODE_PRIVATE)
        val entries = try { JSONArray(prefs.getString("entries", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        // Recalculate from the complete saved history after every newly confirmed round.
        val values = mutableListOf<Double>()
        for (i in 0 until entries.length()) {
            val raw = entries.optJSONObject(i)?.optString("value") ?: continue
            val number = raw.replace("x", "").replace(",", ".").toDoubleOrNull() ?: continue
            if (number >= 1.0 && number <= 10000.0) values.add(number)
        }
        if (values.size < 10) return Pair("در انتظار ۱۰ ضریب واقعی", values.size)
        val sorted = values.sorted()
        val middle = sorted.size / 2
        val median = if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        } else {
            sorted[middle]
        }
        return Pair(String.format(Locale.US, "%.2fx", median), values.size)
    }

    private fun updateOverlay(value: String) {
        val label = overlay ?: return
        val estimate = estimateFromHistory()
        label.post {
            label.text = if (estimate.second < 10) {
                "SAJAD 2000\\nآخرین ضریب ثبت‌شده: $value\\nدر حال جمع‌آوری داده واقعی\\n${estimate.second}/10 ضریب؛ ${10 - estimate.second} ضریب تا شروع تحلیل"
            } else {
                "SAJAD 2000\\nآخرین ضریب ثبت‌شده: $value\\nپیشنهاد آماری دور بعد: ${estimate.first}\\nتحلیل بر پایه ${estimate.second} نتیجه ذخیره‌شده؛ تضمینی نیست"
            }
        }
    }
    private fun updateOverlayDiagnostic(raw: String) {
        val label = overlay ?: return
        label.post {
            label.text = "SAJAD 2000\nدر حال خواندن صفحه بازی...\nضریب x پیدا نشد\nمتن شناسایی‌شده: ${raw.ifBlank { "(خالی)" }}"
        }
    }

    private fun processImage(mediaImage: Image) {
        // ImageReader rows may contain padding; copy the padded frame before cropping.
        val bitmap = try {
            val plane = mediaImage.planes[0]
            val paddedWidth = maxOf(mediaImage.width, plane.rowStride / plane.pixelStride)
            val padded = Bitmap.createBitmap(paddedWidth, mediaImage.height, Bitmap.Config.ARGB_8888)
            try {
                padded.copyPixelsFromBuffer(plane.buffer)
                if (paddedWidth == mediaImage.width) {
                    // createBitmap may return the source itself for a full-size crop.
                    // Keep it alive for ML Kit instead of recycling it here.
                    padded
                } else {
                    Bitmap.createBitmap(padded, 0, 0, mediaImage.width, mediaImage.height).also {
                        padded.recycle()
                    }
                }
            } catch (error: Exception) {
                padded.recycle()
                throw error
            }
        } catch (_: Exception) {
            null
        } finally {
            mediaImage.close()
        }
        if (bitmap == null) {
            busy.set(false)
            return
        }

        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                // Accept only explicit multiplier tokens and require three
                // consecutive matching OCR frames before saving a value.
                val fullText = result.text.replace(',', '.')
                lastOcrPreview = fullText.replace('\n', ' ').take(90)
                val addedHistoryValue = processHistoryRow(extractHistoryRow(result))
                if (addedHistoryValue != null) updateOverlay(addedHistoryValue)
                var detected: String? = null
                val matcher = numberPattern.matcher(fullText)
                while (matcher.find()) {
                    val token = matcher.group(1)?.replace(" ", "") ?: continue
                    val value = token.toDoubleOrNull() ?: continue
                    if (value < 1.0 || value > 10000.0) continue
                    detected = String.format(Locale.US, "%.3fx", value)
                }
                if (detected == null) updateOverlayDiagnostic(lastOcrPreview)
                if (detected == null) {
                    pendingValue = ""
                    pendingCount = 0
                    missingCount++
                    // Treat a new result as a new round only after the multiplier
                    // has disappeared from several consecutive OCR frames.
                    if (missingCount >= 3) savedCurrentDisplay = false
                } else {
                    missingCount = 0
                    if (detected == pendingValue) {
                        pendingCount++
                    } else {
                        pendingValue = detected
                        pendingCount = 1
                        savedCurrentDisplay = false
                    }
                }

                if (detected != null && pendingCount >= 3 && !savedCurrentDisplay) {
                    // The large live multiplier is not the history row. Only the
                    // left-to-right history parser writes round results to storage.
                    savedCurrentDisplay = true
                    lastValue = detected
                }
            }
            .addOnCompleteListener {
                bitmap.recycle()
                busy.set(false)
            }
        } catch (_: Exception) {
            // A synchronous ML Kit failure must not leave capture permanently busy.
            if (!bitmap.isRecycled) bitmap.recycle()
            busy.set(false)
        }
    }

    private data class HistoryToken(val y: Int, val x: Int, val value: String)

    // Newest multiplier is at the far left; older results continue to the right.
    private fun extractHistoryRow(result: Text): List<String> {
        val tokens = mutableListOf<HistoryToken>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val bounds = line.boundingBox ?: continue
                val source = line.text.replace(',', '.')
                val matcher = historyNumberPattern.matcher(source)
                while (matcher.find()) {
                    val value = matcher.group(1)?.replace(',', '.') ?: continue
                    val number = value.toDoubleOrNull() ?: continue
                    if (number < 0.0 || number > 10000.0) continue
                    val fraction = matcher.start().toFloat() / maxOf(1, source.length)
                    val x = bounds.left + (bounds.width() * fraction).toInt()
                    tokens.add(HistoryToken(bounds.centerY(), x, String.format(Locale.US, "%.2fx", number)))
                }
            }
        }
        if (tokens.size < 4) return emptyList()
        val sortedByY = tokens.sortedBy { it.y }
        val rows = mutableListOf<MutableList<HistoryToken>>()
        for (token in sortedByY) {
            val row = rows.lastOrNull()
            if (row == null || token.y - row.map { it.y }.average() > 42.0) rows.add(mutableListOf(token))
            else row.add(token)
        }
        val candidate = rows.filter { it.size >= 4 }.maxByOrNull { it.size } ?: return emptyList()
        // Read right-to-left: oldest at the right edge, newest at the left edge.
        return candidate.sortedByDescending { it.x }.map { it.value }
    }

    // Store rounds chronologically while recognizing the visible row newest-first.
    private fun processHistoryRow(row: List<String>): String? {
        // row is ordered right-to-left: oldest visible result first, newest last.
        if (row.size < 4) return null
        val prefs = getSharedPreferences("sajad_history", MODE_PRIVATE)
        val oldRaw = prefs.getString("row_snapshot", "") ?: ""
        val previous = oldRaw.split("|").filter { it.isNotBlank() }
        if (previous.isEmpty()) {
            row.forEach { saveValue(it) }
            prefs.edit().putString("row_snapshot", row.joinToString("|")).apply()
            return row.lastOrNull()
        }
        if (previous == row) return null
        var overlap = 0
        for (count in minOf(previous.size, row.size) downTo 2) {
            if (row.take(count) == previous.takeLast(count)) { overlap = count; break }
        }
        if (overlap == 0) return null
        val newlyAdded = row.drop(overlap)
        if (newlyAdded.isEmpty()) return null
        newlyAdded.forEach { saveValue(it) }
        prefs.edit().putString("row_snapshot", row.joinToString("|")).apply()
        return newlyAdded.last()
    }

    private fun saveValue(value: String) {
        val prefs = getSharedPreferences("sajad_history", MODE_PRIVATE)
        val entries = try { JSONArray(prefs.getString("entries", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        // Identical multipliers may occur in consecutive rounds; each confirmed
        // round is a separate history entry, so do not deduplicate by value.
        entries.put(JSONObject().put("value", value).put("time", System.currentTimeMillis()))
        // Keep the complete local history; do not silently discard old rounds.
        prefs.edit().putString("entries", entries.toString()).apply()
    }

    private fun stopCapture() {
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null; worker = null
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun removeOverlay() {
        val label = overlay ?: return
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(label) } catch (_: Exception) {}
        overlay = null
        overlayParams = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "SAJAD screen reading", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopCapture()
        recognizer.close()
        super.onDestroy()
    }
}
