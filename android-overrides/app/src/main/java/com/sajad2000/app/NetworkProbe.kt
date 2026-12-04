package com.sajad2000.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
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
                        setRequestProperty("Accept", "application/json, text/plain, */*")
                        setRequestProperty("User-Agent", "SAJAD2000-readonly/0.3")
                    }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val contentType = connection.contentType ?: "نامشخص"
                    report.append(index + 1).append(") ").append(URL(endpoint).host)
                        .append(" — HTTP ").append(code).append('\\n')
                    report.append("   Content-Type: ").append(contentType.take(100)).append('\\n')
                    if (code in 200..299) {
                        val trimmed = body.trim()
                        var parsed = false
                        if (trimmed.isNotEmpty()) {
                            try {
                                when (val root = JSONTokener(trimmed).nextValue()) {
                                    is JSONObject -> {
                                        parsed = true
                                        val candidates = mutableListOf<String>()
                                        scan(root, "$", candidates)
                                        if (candidates.isEmpty()) {
                                            report.append("   JSON object معتبر است؛ فیلد صریح ضریب پیدا نشد.\\n")
                                        } else {
                                            report.append("   فیلدهای عددی مشکوک (تأییدنشده):\\n")
                                            candidates.take(6).forEach { report.append("   • ").append(it).append('\\n') }
                                        }
                                    }
                                    is JSONArray -> {
                                        parsed = true
                                        val candidates = mutableListOf<String>()
                                        scanArray(root, "$", candidates)
                                        report.append("   JSON array معتبر؛ تعداد عضوها: ").append(root.length()).append('\\n')
                                        if (candidates.isEmpty()) report.append("   فیلد صریح ضریب پیدا نشد.\\n")
                                        else candidates.take(6).forEach { report.append("   • ").append(it).append('\\n') }
                                    }
                                    else -> report.append("   پاسخ JSON object/array نیست؛ نوع: ")
                                        .append(root?.javaClass?.simpleName ?: "null").append('\\n')
                                }
                            } catch (_: Exception) {
                                // Keep a short, printable sample to distinguish HTML, plain text and malformed JSON.
                            }
                        }
                        if (!parsed) {
                            val preview = trimmed.replace(Regex("\\s+"), " ").take(180)
                            report.append("   نمونه ابتدای پاسخ: ")
                                .append(if (preview.isBlank()) "[پاسخ خالی]" else preview)
                                .append('\\n')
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
                is JSONArray -> scanArray(value, "$path.$key", out)
            }
        }
    }

    private fun scanArray(array: JSONArray, path: String, out: MutableList<String>) {
        for (i in 0 until minOf(array.length(), 100)) {
            when (val item = array.opt(i)) {
                is JSONObject -> scan(item, "$path[$i]", out)
                is JSONArray -> scanArray(item, "$path[$i]", out)
            }
        }
    }
}
