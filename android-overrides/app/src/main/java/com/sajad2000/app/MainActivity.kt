package com.sajad2000.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.graphics.Color
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val requestCapture = 2001
    private val requestOverlay = 2002
    private lateinit var status: TextView
    private lateinit var historyView: TextView
    private lateinit var guessInput: android.widget.EditText
    private lateinit var guessStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            setBackgroundColor(Color.rgb(13, 23, 39))
        }
        val title = TextView(this).apply {
            text = "SAJAD 2000\nخواندن ضریب و تاریخچه"
            textSize = 23f
            setTextColor(Color.rgb(244, 196, 78))
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "برای شروع، مجوز پنجره شناور و ضبط صفحه لازم است."
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 22, 0, 18)
        }
        val start = Button(this).apply {
            text = "شروع خواندن ضریب و نمایش پنجره"
            setOnClickListener { beginCapture() }
        }
        val stop = Button(this).apply {
            text = "توقف خواندن"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                status.text = "خواندن متوقف شد."
            }
        }
        val refresh = Button(this).apply {
            text = "به‌روزرسانی تاریخچه"
            setOnClickListener { showHistory() }
        }
        val clear = Button(this).apply {
            text = "پاک کردن تاریخچه"
            setOnClickListener {
                getSharedPreferences("sajad_history", MODE_PRIVATE).edit().remove("entries").apply()
                showHistory()
            }
        }
        guessInput = android.widget.EditText(this).apply {
            hint = "حدس تو برای ضریب بعدی (مثلاً 2.50)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }
        val saveGuess = Button(this).apply {
            text = "ثبت حدس من برای دور بعد"
            setOnClickListener {
                val value = guessInput.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (value == null || value < 1.0 || value > 10000.0) {
                    guessStatus.text = "یک عدد معتبر بین ۱ تا ۱۰۰۰۰ وارد کن."
                } else {
                    getSharedPreferences("sajad_history", MODE_PRIVATE).edit()
                        .putString("pending_guess", String.format(Locale.US, "%.2fx", value))
                        .putString("guess_status", "حدس ثبت شد؛ منتظر ضریب واقعی دور بعد هستیم.")
                        .apply()
                    guessStatus.text = "حدس ثبت‌شده: " + String.format(Locale.US, "%.2fx", value)
                    guessInput.text.clear()
                }
            }
        }
        guessStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(244, 196, 78))
            setPadding(0, 8, 0, 8)
        }
        val disclaimer = TextView(this).apply {
            text = "تحلیل آماری فقط بر اساس سوابق ثبت‌شده است و نتیجه دور بعد را تضمین یا پیش‌بینی قطعی نمی‌کند."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 14, 0, 14)
        }
        historyView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 12)
        }
        val scroll = ScrollView(this).apply { addView(historyView) }
        layout.addView(title); layout.addView(status); layout.addView(start)
        layout.addView(stop); layout.addView(refresh); layout.addView(clear)
        layout.addView(guessInput); layout.addView(saveGuess); layout.addView(guessStatus)
        layout.addView(disclaimer); layout.addView(scroll)
        setContentView(layout)
        // Start each fresh app launch with an empty history. Activity recreation
        // (for example, a configuration change) keeps the current session intact.
        if (savedInstanceState == null) {
            getSharedPreferences("sajad_history", MODE_PRIVATE).edit().remove("entries").apply()
        }
        showHistory()
        guessStatus.text = getSharedPreferences("sajad_history", MODE_PRIVATE)
            .getString("guess_status", "هنوز حدسی برای دور بعد ثبت نکرده‌ای.") ?: ""
    }

    private fun beginCapture() {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "مجوز نمایش روی برنامه‌های دیگر را فعال کن و برگرد."
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(intent, requestOverlay)
            return
        }
        requestScreenCapture()
    }

    private fun requestScreenCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
    }

    @Deprecated("Deprecated API retained for device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestOverlay) {
            if (Settings.canDrawOverlays(this)) requestScreenCapture()
            else status.text = "مجوز پنجره شناور فعال نشد."
        } else if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
            }
            startForegroundService(service)
            status.text = "خواندن فعال شد؛ به صفحه بازی برگرد."
        } else if (requestCode == requestCapture) {
            status.text = "مجوز ضبط صفحه داده نشد."
        }
    }

    private fun showHistory() {
        val raw = getSharedPreferences("sajad_history", MODE_PRIVATE).getString("entries", "[]") ?: "[]"
        val entries = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (entries.length() == 0) {
            historyView.text = "هنوز ضریبی ثبت نشده است."
            return
        }
        val out = StringBuilder("تعداد کل ضرایب ذخیره‌شده: ${entries.length()}\nآخرین ضرایب ثبت‌شده (حداکثر ۵۰ مورد):\n\n")
        val dateFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault())
        for (i in entries.length() - 1 downTo maxOf(0, entries.length() - 50)) {
            val item = entries.optJSONObject(i) ?: continue
            out.append(item.optString("value")).append("    ")
                .append(dateFormat.format(Date(item.optLong("time")))).append('\n')
        }
        val historyText = out.toString()
        val styled = android.text.SpannableString(historyText)
        val matcher = Regex("[0-9]+(?:\\.[0-9]+)?x")
        matcher.findAll(historyText).forEach { match ->
            val number = match.value.removeSuffix("x").toDoubleOrNull() ?: return@forEach
            val color = if (number >= 1.70) Color.GREEN else Color.RED
            styled.setSpan(android.text.style.ForegroundColorSpan(color), match.range.first, match.range.last + 1, 0)
        }
        historyView.text = styled
    }
}
