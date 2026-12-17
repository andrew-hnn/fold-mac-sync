package io.github.andrewhnn.foldsync.wear

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** One button. Starting from here (the app is visible) is what lets the mic foreground service record. */
class RecapActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var button: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { gravity = Gravity.CENTER; textSize = 13f }
        button = Button(this).apply { setOnClickListener { toggle() } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            addView(status)
            addView(button)
        })
    }

    override fun onResume() {
        super.onResume()
        render()
        // Scheduled starts go through Shizuku; ask for its permission once while the app is on screen.
        runCatching {
            if (rikka.shizuku.Shizuku.pingBinder() && rikka.shizuku.Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
                rikka.shizuku.Shizuku.requestPermission(7)
        }
    }

    private fun render() {
        val on = RecordService.running
        status.setText(if (on) R.string.recording else R.string.idle)
        button.setText(if (on) R.string.stop else R.string.start)
    }

    private fun toggle() {
        if (RecordService.running) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
            button.postDelayed(::render, 300)
            return
        }
        val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        startForegroundService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_START))
        button.postDelayed(::render, 300)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggle()
    }
}
