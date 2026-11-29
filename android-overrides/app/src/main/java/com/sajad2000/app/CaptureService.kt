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
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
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
    // Complete detected history is persisted; the in-memory list is loaded at capture start.
    private val allMultipliers = mutableListOf<Double>()
    private var previousHistoryRow: List<String> = emptyList()
    private val busy = AtomicBoolean(false)
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val numberPattern = Pattern.compile("(?<![0-9])([0-9]{1,5}(?:[.,]\\s*[0-9]{1,4})?)\\s*[xX×](?![a-zA-Z])", Pattern.CASE_INSENSITIVE)
    private val historyNumberPattern = Pattern.compile("(?<![0-9.])([0-9]{1,5}(?:[.,][0-9]{1,4})?)(?![0-9.])")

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
        loadSavedHistory()
        previousHistoryRow = emptyList()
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
            text = "تشخیص: —  |  پیشنهاد: —  |  تحلیل: ۰"
            textSize = 12f
            maxLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_RTL
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            setPadding(12, 12, 12, 12)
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
        if (allMultipliers.size < 10) return Pair("پس از ۱۰ ضریب", allMultipliers.size)

        // Classify the full stored history into multiplier bands, then use
        // the median of the most common band as a transparent baseline.
        val bands = listOf(
            allMultipliers.filter { it < 1.5 },
            allMultipliers.filter { it >= 1.5 && it < 2.0 },
            allMultipliers.filter { it >= 2.0 && it < 3.0 },
            allMultipliers.filter { it >= 3.0 && it < 5.0 },
            allMultipliers.filter { it >= 5.0 }
        )
        val dominant = bands.maxByOrNull { it.size }?.takeIf { it.isNotEmpty() } ?: allMultipliers
        val sorted = dominant.sorted()
        val middle = sorted.size / 2
        val median = if (sorted.size % 2 == 0)
            (sorted[middle - 1] + sorted[middle]) / 2.0
        else sorted[middle]
        return Pair(String.format(Locale.US, "%.2fx", median), allMultipliers.size)
    }

    private fun updateOverlay(value: String) {
        val label = overlay ?: return
        val estimate = estimateFromHistory()
        label.post {
            val display = "تشخیص: $value  |  پیشنهاد: ${estimate.first}  |  تحلیل: ${estimate.second}"
            val styled = SpannableString(display)
            fun colorMultiplier(token: String, marker: String) {
                val start = display.indexOf(marker + token)
                val n = token.removeSuffix("x").toDoubleOrNull() ?: return
                if (start >= 0) {
                    val color = if (n >= 1.70) Color.GREEN else Color.RED
                    styled.setSpan(ForegroundColorSpan(color), start + marker.length, start + marker.length + token.length, 0)
                }
            }
            colorMultiplier(value, "تشخیص: ")
            if (estimate.second >= 10) colorMultiplier(estimate.first, "پیشنهاد: ")
            label.text = styled
        }
    }
    private fun updateOverlayDiagnostic(raw: String) {
        val label = overlay ?: return
        label.post {
            label.text = "تشخیص: در انتظار  |  پیشنهاد: —  |  تحلیل: ${allMultipliers.size}"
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
                if (detected == null && allMultipliers.isEmpty()) updateOverlayDiagnostic(lastOcrPreview)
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

    // Extract explicit multiplier labels (number followed by x), not unrelated UI numbers.
    // The newest multiplier is at the far left; older results continue to the right.
    private fun extractHistoryRow(result: Text): List<String> {
        val tokens = mutableListOf<HistoryToken>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val bounds = line.boundingBox ?: continue
                val source = line.text.replace(',', '.')
                val matcher = numberPattern.matcher(source)
                while (matcher.find()) {
                    val value = matcher.group(1)?.replace(" ", "") ?: continue
                    val number = value.toDoubleOrNull() ?: continue
                    if (number < 1.0 || number > 10000.0) continue
                    val fraction = matcher.start().toFloat() / maxOf(1, source.length)
                    val x = bounds.left + (bounds.width() * fraction).toInt()
                    tokens.add(HistoryToken(bounds.centerY(), x, String.format(Locale.US, "%.2fx", number)))
                }
            }
        }
        if (tokens.isEmpty()) return emptyList()
        val sortedByY = tokens.sortedBy { it.y }
        val rows = mutableListOf<MutableList<HistoryToken>>()
        for (token in sortedByY) {
            val row = rows.lastOrNull()
            if (row == null || token.y - row.map { it.y }.average() > 42.0) rows.add(mutableListOf(token))
            else row.add(token)
        }
        val candidate = rows.maxByOrNull { it.size } ?: return emptyList()
        // Preserve the ten (or more, when visible) multipliers shown by the game.
        return candidate.sortedByDescending { it.x }.map { it.value }
    }

    // Row is ordered oldest-to-newest (right edge to left edge on the game screen).
    // Keep all detected values for the current capture session.
    private fun processHistoryRow(row: List<String>): String? {
        if (row.isEmpty()) return null
        if (previousHistoryRow.isEmpty()) {
            // On a resumed session, the visible row may already be in saved history.
            // Match its oldest-to-newest prefix against the persisted tail to avoid duplicates.
            var savedOverlap = 0
            if (allMultipliers.isEmpty()) {
                row.forEach { raw -> appendHistoryValue(raw) }
                savedOverlap = row.size
            } else {
                for (count in minOf(allMultipliers.size, row.size) downTo 1) {
                    val rowPrefix = row.take(count).map {
                        it.replace("x", "").replace(",", ".").toDoubleOrNull()
                    }
                    if (rowPrefix.all { it != null } &&
                        rowPrefix.map { it!! } == allMultipliers.takeLast(count)) {
                        savedOverlap = count
                        break
                    }
                }
                row.drop(savedOverlap).forEach { raw -> appendHistoryValue(raw) }
            }
            previousHistoryRow = row.toList()
            return row.lastOrNull()
        }
        if (previousHistoryRow == row) return null

        var overlap = 0
        for (count in minOf(previousHistoryRow.size, row.size) downTo 1) {
            if (row.take(count) == previousHistoryRow.takeLast(count)) {
                overlap = count
                break
            }
        }
        if (overlap == 0) return null

        val newlyAdded = row.drop(overlap)
        if (newlyAdded.isEmpty()) return null
        newlyAdded.forEach { raw -> appendHistoryValue(raw) }
        previousHistoryRow = row.toList()
        return newlyAdded.last()
    }

    private fun loadSavedHistory() {
        allMultipliers.clear()
        val prefs = getSharedPreferences("sajad_history", MODE_PRIVATE)
        val entries = try { org.json.JSONArray(prefs.getString("entries", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            val value = item.optString("value").replace("x", "").replace(",", ".").toDoubleOrNull() ?: continue
            if (value in 0.0..10000.0) allMultipliers.add(value)
        }
    }

    private fun appendHistoryValue(raw: String) {
        val number = raw.replace("x", "").replace(",", ".").toDoubleOrNull() ?: return
        if (number < 0.0 || number > 10000.0) return
        // Persist every newly detected historical multiplier.
        allMultipliers.add(number)
        val prefs = getSharedPreferences("sajad_history", MODE_PRIVATE)
        val entries = try { org.json.JSONArray(prefs.getString("entries", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        entries.put(org.json.JSONObject().put("value", String.format(Locale.US, "%.2fx", number)).put("time", System.currentTimeMillis()))
        val pendingGuess = prefs.getString("pending_guess", null)
        val edit = prefs.edit().putString("entries", entries.toString())
        if (!pendingGuess.isNullOrBlank()) {
            val guessed = pendingGuess.removeSuffix("x").toDoubleOrNull()
            if (guessed != null) {
                val difference = kotlin.math.abs(guessed - number)
                val status = if (difference < 0.01) "حدس تو دقیق بود!" else
                    "نتیجه حدس تو: ${String.format(Locale.US, "%.2fx", guessed)} | واقعی: ${String.format(Locale.US, "%.2fx", number)} | اختلاف: ${String.format(Locale.US, "%.2f", difference)}"
                edit.putString("guess_status", status)
                    .putString("last_guess_result", org.json.JSONObject()
                        .put("guess", guessed).put("actual", number)
                        .put("difference", difference).put("time", System.currentTimeMillis()).toString())
                    .remove("pending_guess")
            }
        }
        edit.apply()
    }

    private fun stopCapture() {
        // Keep saved history when capture stops; the next session resumes from it.
        previousHistoryRow = emptyList()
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
