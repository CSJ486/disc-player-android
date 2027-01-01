package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.MediaLibraryRepository
import com.example.data.RecentMediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaLibraryRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = MediaLibraryRepository(db.discDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Disc Player", context.getString(R.string.app_name))
    }

    @Test
    fun `room repository persists recent media, playback history, and resume positions`() = runTest {
        db.discDao().upsertRecentMedia(
            RecentMediaEntity(
                uriString = "content://test/demo.iso",
                title = "Demo ISO",
                discType = "DVD_VIDEO",
                imageFormat = "ISO Image (.iso)",
                isTreeUri = false,
                sizeBytes = 102400L,
                trackCount = 2
            )
        )
        val recents = repo.recentMedia.first()
        assertEquals(1, recents.size)
        assertEquals("Demo ISO", recents[0].title)

        repo.recordPlayback("content://test/demo.iso", "Title 1", "DVD-Video", false, 600_000L)
        val history = repo.playbackHistory.first()
        assertEquals(1, history.size)
        assertEquals("Title 1", history[0].title)

        repo.saveResumePosition("key_1", 125_000L, 600_000L)
        assertEquals(125_000L, repo.getResumePosition("key_1"))

        repo.clearHistory()
        assertTrue(repo.playbackHistory.first().isEmpty())
        assertEquals(0L, repo.getResumePosition("key_1"))
    }
}
