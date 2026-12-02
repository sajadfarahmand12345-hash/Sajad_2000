package com.sajad2000.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Read-only connectivity/config probe for the six app14.json endpoints found
 * as strings in the inspected APK. A config field is never treated as a live
 * game multiplier unless independently verified against the displayed result.
 */
object NetworkProbe {
    private val executor = Executors.newSingleThreadExecutor()
    private val endpoints = listOf(
        "https://pub-31f6c9cab2c244cbad32f861511db5f8.r2.dev/app14.json",
        "https://irservers.co/apps/app14.json",
        "https://s3.amazonaws.com/plamingers/js/apps/app14.json",
        "https://googlefbases.com/apps/app14.json",
        "https://plamingers.s3.amazonaws.com/js/apps/app14.json",
        "https://googlefbases.co/apps/app14.json"
    )

    fun check(done: (String) -> Unit) {
        executor.execute {
            val report = StringBuilder("گزارش بررسی منابع آنلاین (فقط‌خواندنی):\\n")
            endpoints.forEachIndexed { index, endpoint ->
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 8000
                        instanceFollowRedirects = true
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("User-Agent", "SAJAD2000-readonly/0.2")
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText().take(500_000) }.orEmpty()
                    report.append(index + 1).append(") ").append(URL(endpoint).host)
                        .append(" — HTTP ").append(code).append('\\n')
                    if (code in 200..299) {
                        try {
                            val candidates = mutableListOf<String>()
                            scan(JSONObject(body), "$", candidates)
                            if (candidates.isEmpty()) {
                                report.append("   JSON دریافت شد؛ فیلد صریحِ ضریب پیدا نشد.\\n")
                            } else {
                                report.append("   فیلدهای عددیِ مشکوک (تأییدنشده):\\n")
                                candidates.take(6).forEach { report.append("   • ").append(it).append('\\n') }
                            }
                        } catch (_: Exception) {
                            report.append("   پاسخ دریافت شد، اما JSON قابل‌خواندن نبود.\\n")
                        }
                    } else {
                        report.append("   پاسخ موفق نبود؛ ضریبی استخراج نشد.\\n")
                    }
                } catch (e: Exception) {
                    report.append(index + 1).append(") ").append(URL(endpoint).host)
                        .append(" — خطا: ").append(e.javaClass.simpleName).append('\\n')
                } finally {
                    connection?.disconnect()
                }
            }
            report.append("\\nوجود فیلد factor/multiplier در فایل تنظیمات به‌تنهایی ضریب زنده یا ضریب دور بعد را ثابت نمی‌کند.")
            done(report.toString())
        }
    }

    private fun scan(obj: JSONObject, path: String, out: MutableList<String>) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            val normalized = key.lowercase(Locale.ROOT)
            if ((normalized.contains("multiplier") || normalized.contains("factor") ||
                    normalized == "coef" || normalized == "coefficient") &&
                (value is Number || value is String)) {
                out.add("$path.$key = ${value.toString().take(80)}")
            }
            when (value) {
                is JSONObject -> scan(value, "$path.$key", out)
                is JSONArray -> for (i in 0 until minOf(value.length(), 100)) {
                    val item = value.opt(i)
                    if (item is JSONObject) scan(item, "$path.$key[$i]", out)
                }
            }
        }
    }
}
