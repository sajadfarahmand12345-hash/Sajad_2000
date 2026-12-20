package com.sajad.colorfinder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4101
    private val requestVideo = 4103
    private val requestImage = 4104
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var results: TextView
    private var videoUri: Uri? = null
    private var imageUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4102)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
        }
        root.addView(TextView(this).apply {
            text = "SAJAD COLOR FINDER\nنسخه آزمایشی ۰٫۲"
            textSize = 23f
        })
        status = TextView(this).apply {
            text = "برای مقایسه، ویدئوی آرشیو و سپس عکس نمونه را انتخاب کن."
            textSize = 16f
            setPadding(0, 20, 0, 16)
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "شروع ضبط صفحه"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(manager.createScreenCaptureIntent(), requestCapture)
            }
        })
        root.addView(Button(this).apply {
            text = "توقف ضبط"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                status.text = "درخواست توقف ارسال شد. ویدئو در پوشه Movies/SAJAD_COLOR_FINDER ذخیره می‌شود."
            }
        })
        root.addView(Button(this).apply {
            text = "انتخاب ویدئوی آرشیو"
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(i, requestVideo)
            }
        })
        root.addView(Button(this).apply {
            text = "انتخاب عکس برای پیدا کردن نمونه مشابه"
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(i, requestImage)
            }
        })
        root.addView(Button(this).apply {
            text = "مقایسه عکس با ویدئو و نمایش ۱۰ نمونه"
            setOnClickListener { runComparison() }
        })
        results = TextView(this).apply {
            textSize = 15f
            setPadding(0, 18, 0, 30)
            gravity = Gravity.START
        }
        root.addView(results)
        setContentView(ScrollView(this).apply { addView(root) })

        val prefs = getSharedPreferences("archive", MODE_PRIVATE)
        videoUri = prefs.getString("video_uri", null)?.let { Uri.parse(it) }
        imageUri = prefs.getString("image_uri", null)?.let { Uri.parse(it) }
        refreshSelectionStatus()
    }

    private fun refreshSelectionStatus() {
        status.text = "ویدئو: " + (if (videoUri != null) "انتخاب شده" else "انتخاب نشده") +
            "\nعکس: " + (if (imageUri != null) "انتخاب شده" else "انتخاب نشده")
    }

    private fun runComparison() {
        val video = videoUri
        val image = imageUri
        if (video == null || image == null) {
            status.text = "اول ویدئوی آرشیو و عکس نمونه را انتخاب کن."
            return
        }
        status.text = "در حال بررسی ویدئو؛ بسته به طول فیلم ممکن است زمان ببرد..."
        results.text = ""
        worker.execute {
            try {
                val matches = SimilarityAnalyzer.findMatches(this, video, image)
                runOnUiThread {
                    if (matches.isEmpty()) {
                        results.text = "نمونه‌ای پیدا نشد یا خواندن فایل ممکن نبود."
                    } else {
                        results.text = matches.mapIndexed { index, item ->
                            val seconds = item.timeMs / 1000
                            val stamp = String.format("%02d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60)
                            "${index + 1}) شباهت تقریبی ${item.score}%  |  زمان $stamp\nقرمز: ${item.redCount}  سبز: ${item.greenCount}\nضرایب خوانده‌شده: ${item.multipliers.ifBlank { "متنی تشخیص داده نشد" }}\nالگوی رنگ: ${item.colorPattern}\n${item.text}"
                        }.joinToString("\n\n")
                    }
                    status.text = "مقایسه تمام شد. نتیجه‌ها تقریبی‌اند و پیش‌بینی دور بعد نیستند."
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "خطا در مقایسه: " + (e.message ?: "نامشخص") }
            }
        }
    }

    @Deprecated("Compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                val serviceIntent = Intent(this, CaptureService::class.java).apply {
                    action = CaptureService.ACTION_START
                    putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(CaptureService.EXTRA_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
                status.text = "ضبط فعال است. بازی باید روی صفحه قابل مشاهده بماند."
            } else {
                status.text = "مجوز ضبط داده نشد."
            }
            return
        }
        if (resultCode != Activity.RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == requestVideo || requestCode == requestImage) {
            try {
                val readFlag = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
                contentResolver.takePersistableUriPermission(uri, readFlag)
            } catch (_: Exception) {}
            if (requestCode == requestVideo) videoUri = uri else imageUri = uri
            getSharedPreferences("archive", MODE_PRIVATE).edit()
                .putString(if (requestCode == requestVideo) "video_uri" else "image_uri", uri.toString()).apply()
            refreshSelectionStatus()
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
