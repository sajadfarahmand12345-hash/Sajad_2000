package com.sajad.colorfinder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SimilarMatch(
    val timeMs: Long,
    val score: Int,
    val text: String,
    val redCount: Int,
    val greenCount: Int,
    val colorPattern: String,
    val multipliers: String
)

object SimilarityAnalyzer {
    private const val GRID_W = 16
    private const val GRID_H = 9
    private const val SAMPLE_STEP_MS = 5_000L

    fun findMatches(context: Context, video: Uri, sample: Uri): List<SimilarMatch> {
        val retriever = MediaMetadataRetriever()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        var sampleBitmap: Bitmap? = null
        try {
            retriever.setDataSource(context, video)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: return emptyList()
            sampleBitmap = context.contentResolver.openInputStream(sample)?.use {
                BitmapFactory.decodeStream(it)
            } ?: return emptyList()

            val sampleSignature = colorSignature(sampleBitmap)
            val sampleTokens = tokens(recognize(recognizer, sampleBitmap))
            val candidates = ArrayList<FrameCandidate>()
            var time = 0L
            while (time < duration) {
                val frame = retriever.getFrameAtTime(time * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (frame != null) {
                    try {
                        val signature = colorSignature(frame)
                        val score = signatureSimilarity(sampleSignature, signature)
                        candidates.add(FrameCandidate(time, score, signature))
                    } finally {
                        frame.recycle()
                    }
                }
                time += SAMPLE_STEP_MS
            }

            // OCR is intentionally limited to the strongest visual/color candidates.
            val visualShortlist = candidates.sortedByDescending { it.colorScore }.take(40)
            val ranked = visualShortlist.map { candidate ->
                val frame = retriever.getFrameAtTime(candidate.timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                val frameText = if (frame != null) {
                    try { recognize(recognizer, frame) } finally { frame.recycle() }
                } else ""
                val textScore = tokenSimilarity(sampleTokens, tokens(frameText))
                val combined = (candidate.colorScore * 0.75 + textScore * 25.0).toInt().coerceIn(0, 100)
                SimilarMatch(
                    candidate.timeMs,
                    combined,
                    frameText.take(180),
                    candidate.signature.redCount,
                    candidate.signature.greenCount,
                    candidate.signature.pattern,
                    extractMultipliers(frameText)
                )
            }

            val chosen = ArrayList<SimilarMatch>()
            for (candidate in ranked.sortedByDescending { it.score }) {
                if (chosen.none { abs(it.timeMs - candidate.timeMs) < 10_000L }) {
                    chosen.add(candidate)
                    if (chosen.size == 10) break
                }
            }
            return chosen
        } finally {
            try { sampleBitmap?.recycle() } catch (_: Exception) {}
            try { recognizer.close() } catch (_: Exception) {}
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private data class ColorSignature(
        val cells: IntArray,
        val redCount: Int,
        val greenCount: Int,
        val pattern: String
    )

    private data class FrameCandidate(
        val timeMs: Long,
        val colorScore: Int,
        val signature: ColorSignature
    )

    private fun colorSignature(bitmap: Bitmap): ColorSignature {
        val small = Bitmap.createScaledBitmap(bitmap, GRID_W, GRID_H, true)
        val cells = IntArray(GRID_W * GRID_H)
        var reds = 0
        var greens = 0
        val pattern = StringBuilder(cells.size)
        for (y in 0 until GRID_H) {
            for (x in 0 until GRID_W) {
                val pixel = small.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val saturation = if (maxC == 0) 0 else (maxC - minC) * 255 / maxC
                val value = maxC
                val type = when {
                    saturation > 75 && r > g * 1.28 && r > b * 1.20 && value > 65 -> 1
                    saturation > 65 && g > r * 1.18 && g > b * 1.08 && value > 55 -> 2
                    else -> 0
                }
                val index = y * GRID_W + x
                cells[index] = type
                if (type == 1) reds++
                if (type == 2) greens++
                pattern.append(when (type) { 1 -> 'R'; 2 -> 'G'; else -> '.' })
            }
        }
        small.recycle()
        return ColorSignature(cells, reds, greens, pattern.toString())
    }

    private fun signatureSimilarity(a: ColorSignature, b: ColorSignature): Int {
        var same = 0
        for (i in a.cells.indices) {
            if (a.cells[i] == b.cells[i]) same++
        }
        val gridScore = same.toDouble() / a.cells.size
        val totalA = max(1, a.redCount + a.greenCount)
        val totalB = max(1, b.redCount + b.greenCount)
        val redBalance = 1.0 - min(1.0, abs(a.redCount.toDouble() / totalA - b.redCount.toDouble() / totalB))
        val greenBalance = 1.0 - min(1.0, abs(a.greenCount.toDouble() / totalA - b.greenCount.toDouble() / totalB))
        return ((gridScore * 0.8 + (redBalance + greenBalance) * 0.1) * 100).toInt().coerceIn(0, 100)
    }

    private fun recognize(recognizer: com.google.mlkit.vision.text.TextRecognizer, bitmap: Bitmap): String {
        return try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 15, TimeUnit.SECONDS).text
        } catch (_: Exception) { "" }
    }

    private fun tokens(text: String): Set<String> =
        text.lowercase(Locale.ROOT).replace(',', '.')
            .split(Regex("[^\\p{L}\\p{N}.x]+"))
            .filter { it.length >= 2 }.toSet()

    private fun extractMultipliers(text: String): String =
        Regex("(?i)\\b\\d+(?:[.,]\\d+)?\\s*x\\b").findAll(text)
            .map { it.value.replace(" ", "").replace(",", ".").lowercase(Locale.ROOT) }
            .distinct().take(20).joinToString("، ")

    private fun tokenSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
    }
}
