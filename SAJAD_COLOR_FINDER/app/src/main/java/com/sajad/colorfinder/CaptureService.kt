package com.sajad.colorfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CaptureService : Service() {
    private var recorder: MediaRecorder? = null
    private var projection: MediaProjection? = null
    private var descriptor: ParcelFileDescriptor? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_START -> {
                startForeground(2107, notification("ضبط صفحه در حال انجام است"))
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                if (data != null) startRecording(code, data)
            }
        }
        return START_NOT_STICKY
    }
    private fun startRecording(code: Int, data: Intent) {
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            val w = (dm.widthPixels / 2) * 2
            val h = (dm.heightPixels / 2) * 2
            val name = "SCF_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SAJAD_COLOR_FINDER")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: error("ساخت فایل ناموفق بود")
            descriptor = contentResolver.openFileDescriptor(uri, "w") ?: error("باز کردن فایل ناموفق بود")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            recorder = r
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setVideoEncodingBitRate(3_000_000)
            r.setVideoFrameRate(12)
            r.setVideoSize(w, h)
            r.setOutputFile(descriptor!!.fileDescriptor)
            r.prepare()
            val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = pm.getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopRecording() }
            }, android.os.Handler(mainLooper))
            projection?.createVirtualDisplay("SCF", w, h, dm.densityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null)
            r.start()
        } catch (e: Exception) {
            stopRecording()
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(2107, notification("خطا در ضبط: " + (e.message ?: "نامشخص")))
        }
    }
    private fun stopRecording() {
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { descriptor?.close() } catch (_: Exception) {}
        descriptor = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    private fun notification(msg: String): Notification {
        val id = "scf_capture"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(id, "ضبط صفحه", NotificationManager.IMPORTANCE_LOW))
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, id) else Notification.Builder(this)
        return b.setContentTitle("SAJAD COLOR FINDER").setContentText(msg)
            .setSmallIcon(android.R.drawable.presence_video_online).setOngoing(true).build()
    }
    override fun onDestroy() {
        try { recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { descriptor?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
    companion object {
        const val ACTION_START = "com.sajad.colorfinder.START"
        const val ACTION_STOP = "com.sajad.colorfinder.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"
    }
}
