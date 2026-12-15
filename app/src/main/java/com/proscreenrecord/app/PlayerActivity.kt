package com.proscreenrecord.app

import android.net.Uri
import android.os.Bundle
import android.widget.MediaController
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class PlayerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        val path = intent.getStringExtra("path") ?: return finish()
        val v = findViewById<VideoView>(R.id.video)
        val mc = MediaController(this)
        mc.setAnchorView(v)
        v.setMediaController(mc)
        v.setVideoURI(Uri.fromFile(File(path)))
        v.setOnPreparedListener { v.start(); mc.show(2500) }
        v.setOnCompletionListener { mc.show(0) }
    }
}
