package com.maxrave.kotlinytmusicscraper

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry

/** Gives a CPU diagnostic the same visible-app scheduling class as opening the player. */
class IsolatedPlaybackProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        setContentView(TextView(this).apply {
            text = "Playback check\nNo sound"
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.LTGRAY)
            setBackgroundColor(android.graphics.Color.BLACK)
            textSize = 16f
        })
    }
}

internal fun openPlaybackProbe(): Activity {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
    return instrumentation.startActivitySync(Intent(context, IsolatedPlaybackProbeActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun closePlaybackProbe(activity: Activity) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
}
