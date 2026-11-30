package com.sajad2000.app

// Shared in-memory history for the current app process only.
object SessionHistory {
    val values: MutableList<Double> = mutableListOf()
    @Volatile var onChanged: (() -> Unit)? = null

    fun notifyChanged() {
        onChanged?.invoke()
    }
}
