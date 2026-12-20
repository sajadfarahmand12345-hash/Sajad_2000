package com.sajad.colorfinder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val requestCapture = 4101
    private lateinit var status: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4102)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        layout.addView(TextView(this).apply { text = "SAJAD COLOR FINDER\nنسخه آزمایشی ۰٫۱"; textSize = 23f })
        status = TextView(this).apply { text = "بازی را باز نگه دار؛ سپس ضبط صفحه را شروع کن."; textSize = 16f; setPadding(0,24,0,24) }
        layout.addView(status)
        layout.addView(Button(this).apply { text = "شروع ضبط صفحه"; setOnClickListener {
            val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(m.createScreenCaptureIntent(), requestCapture)
        }})
        layout.addView(Button(this).apply { text = "توقف ضبط"; setOnClickListener {
            startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            status.text = "درخواست توقف ارسال شد. ویدئو در Movies/SAJAD_COLOR_FINDER ذخیره می‌شود."
        }})
        setContentView(layout)
    }
    @Deprecated("Compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == Activity.RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            status.text = "ضبط فعال است. بازی باید روی صفحه قابل مشاهده بماند."
        } else status.text = "مجوز ضبط داده نشد."
    }
}
