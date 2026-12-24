package com.odininputmirror.ui

/** Milliseconds for measuring waits. Never the wall clock: setting the time would cut or stretch them. */
internal fun monotonicMs(): Long = System.nanoTime() / 1_000_000
