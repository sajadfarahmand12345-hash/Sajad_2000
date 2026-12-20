package com.sajad.colorfinder

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

data class SimilarMatch(val timeMs: Long, val score: Int, val text: String)

object SimilarityAnalyzer {
    fun findMatches(context: Context, video: Uri, sample: Uri): List<SimilarMatch> {
        val retriever = MediaMetadataRetriever()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            retriever.setDataSource(context, video)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: return emptyList()
            val sampleBitmap = context.contentResolver.openInputStream(sample)?.use {
                android.graphics.BitmapFactory.decodeStream(it)
            } ?: return emptyList()
            val sampleText = recognize(recognizer, sampleBitmap)
            val sampleTokens = tokens(sampleText)
            val candidates = ArrayList<SimilarMatch>()
            val stepMs = 5_000L
            var time = 0L
            while (time < duration) {
                val frame = retriever.getFrameAtTime(time * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (frame != null) {
                    try {
                        val frameText = recognize(recognizer, frame)
                        val visual = visualSimilarity(sampleBitmap, frame)
                        val textScore = tokenSimilarity(sampleTokens, tokens(frameText))
                        val score = (visual * 0.65 + textScore * 0.35).toInt().coerceIn(0, 100)
                        candidates.add(SimilarMatch(time, score, frameText.take(180)))
                    } finally {
                        frame.recycle()
                    }
                }
                time += stepMs
            }
            sampleBitmap.recycle()
            val sorted = candidates.sortedByDescending { it.score }
            val chosen = ArrayList<SimilarMatch>()
            for (candidate in sorted) {
                if (chosen.none { abs(it.timeMs - candidate.timeMs) < 10_000L }) {
                    chosen.add(candidate)
                    if (chosen.size == 10) break
                }
            }
            return chosen
        } finally {
            try { recognizer.close() } catch (_: Exception) {}
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun recognize(recognizer: com.google.mlkit.vision.text.TextRecognizer, bitmap: Bitmap): String {
        return try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 20, TimeUnit.SECONDS).text
        } catch (_: Exception) { "" }
    }

    private fun tokens(text: String): Set<String> =
        text.lowercase(Locale.ROOT).replace(',', '.')
            .split(Regex("[^\\p{L}\\p{N}.x]+"))
            .filter { it.length >= 2 }.toSet()

    private fun tokenSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 0.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
    }

    private fun visualSimilarity(a: Bitmap, b: Bitmap): Double {
        val aa = Bitmap.createScaledBitmap(a, 24, 24, true)
        val bb = Bitmap.createScaledBitmap(b, 24, 24, true)
        var total = 0.0
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = aa.getPixel(x, y)
            val q = bb.getPixel(x, y)
            val dr = ((p shr 16) and 255) - ((q shr 16) and 255)
            val dg = ((p shr 8) and 255) - ((q shr 8) and 255)
            val db = (p and 255) - (q and 255)
            total += sqrt((dr * dr + dg * dg + db * db).toDouble()) / 441.67
        }
        aa.recycle()
        bb.recycle()
        return (1.0 - total / (24.0 * 24.0)).coerceIn(0.0, 1.0)
    }
}
