package io.audiobridge.androidapp.network

fun interface MonotonicClock {
    fun nowMicros(): Long

    companion object {
        val SYSTEM = MonotonicClock { System.nanoTime() / 1_000L }
    }
}
