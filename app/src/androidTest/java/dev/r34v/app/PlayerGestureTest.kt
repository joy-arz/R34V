package dev.r34v.app

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PlayerGestureTest {
    private val runner
        get() = InstrumentationRegistry.getInstrumentation()

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (
            node.contentDescription?.toString() == label ||
                node.text?.toString()?.contains(label) == true
        )
            return node
        for (i in 0 until node.childCount) find(node.getChild(i), label)?.let {
            return it
        }
        return null
    }

    private fun node(label: String): AccessibilityNodeInfo {
        repeat(50) {
            find(runner.uiAutomation.rootInActiveWindow, label)?.let {
                return it
            }
            Thread.sleep(100)
        }
        error("Missing " + label)
    }

    private fun tap(bounds: Rect, fraction: Float) {
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event =
                MotionEvent.obtain(
                    start,
                    SystemClock.uptimeMillis(),
                    action,
                    bounds.left + bounds.width() * fraction,
                    bounds.exactCenterY(),
                    0,
                )
            runner.sendPointerSync(event)
            event.recycle()
        }
    }

    private fun position(): Int =
        node(" / 0:16").text.toString().substringBefore(" /").substringAfter(':').toInt()

    @Test
    fun sampleDoubleTap() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("samples") == "true")
        val start =
            Intent(runner.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = runner.startActivitySync(start) as MainActivity
        try {
            runner.runOnMainSync {
                val library = ViewModelProvider(activity)[Library::class.java]
                check(library.accepted)
                library.play(samples[1], 1500)
            }
            val bounds = Rect()
            node("Pause").getBoundsInScreen(bounds)
            tap(bounds, .5f)
            node("Play")
            Thread.sleep(420)
            val initial = position()
            node("Video controls").getBoundsInScreen(bounds)
            fun skip(fraction: Float): Int {
                tap(bounds, fraction)
                Thread.sleep(80)
                tap(bounds, fraction)
                Thread.sleep(670)
                return position()
            }
            assertEquals(initial + 5, skip(.83f))
            assertEquals(initial, skip(.17f))
        } finally {
            runner.runOnMainSync { activity.finish() }
        }
    }
}
