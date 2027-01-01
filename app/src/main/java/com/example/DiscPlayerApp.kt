package com.example

import android.app.Application
import com.example.data.AppDatabase
import com.example.data.AppPreferences
import com.example.data.MediaLibraryRepository
import com.example.disc.DiscIdentifier
import com.example.player.DiscPlayerEngine
import com.example.player.FFmpegPlayer
import com.example.player.PlaybackController

class AppContainer(application: Application) {
    val database: AppDatabase = AppDatabase.getInstance(application)
    val repository: MediaLibraryRepository = MediaLibraryRepository(database.discDao())
    val preferences: AppPreferences = AppPreferences(application)
    val discIdentifier: DiscIdentifier = DiscIdentifier()
    val playerEngine: DiscPlayerEngine = DiscPlayerEngine(application, repository)
    val ffmpegPlayer: FFmpegPlayer = FFmpegPlayer(application)
    val playbackController: PlaybackController = PlaybackController(playerEngine, ffmpegPlayer)
}

class DiscPlayerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTerminate() {
        container.playbackController.release()
        super.onTerminate()
    }
}
