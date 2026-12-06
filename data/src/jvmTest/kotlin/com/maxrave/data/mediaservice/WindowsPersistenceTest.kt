package com.maxrave.data.mediaservice

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.recommendation.RadioDuplicateGuard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*

class WindowsPersistenceTest {
    private fun song(id: String) = Track(null, listOf(Artist("artist", "Artist")), null, 200, true, false, null, null, "Song $id", id, null, null, null, null)

    @Test fun radioHistorySurvivesRestartAndDoesNotAlterOtherFiles() {
        val dir = Files.createTempDirectory("rishify-radio-test").toFile()
        val db = dir.resolve("existing.db").apply { writeText("untouched database sentinel") }
        val history = dir.resolve("radio.json")
        RadioRecentStore(history).record(song("played"))
        val restarted = RadioRecentStore(history)
        assertEquals(listOf("played"), restarted.recent().map { it.videoId })
        val guard = RadioDuplicateGuard().apply { restarted.recent().forEach(::remember) }
        assertTrue(guard.filter(listOf(song("played")), emptyList(), 15).isEmpty())
        assertEquals("untouched database sentinel", db.readText())
        restarted.record(song("played"))
        assertEquals(1, RadioRecentStore(history).recent().size)
    }
    @Test fun malformedRadioHistoryDoesNotPreventStartup() {
        val file = Files.createTempFile("radio-invalid", ".json").toFile().apply { writeText("broken") }
        assertTrue(RadioRecentStore(file).recent().isEmpty())
    }
    @Suppress("UNCHECKED_CAST")
    private fun store(file: java.io.File): DataStore<Preferences> {
        val constructor = Class.forName("com.maxrave.data.dataStore.WindowsSafePreferencesDataStore")
            .getDeclaredConstructor(java.io.File::class.java).apply { isAccessible = true }
        return constructor.newInstance(file) as DataStore<Preferences>
    }
    @Test fun existingPreferencesKeepUnknownKeysAndEqualizerAcrossRestart() = runBlocking {
        val file = Files.createTempDirectory("rishify-prefs-test").resolve("settings.preferences_pb").toFile()
        val existing = store(file)
        val unknown = stringPreferencesKey("future_unknown_setting")
        val bands = stringPreferencesKey("equalizer_bands")
        existing.updateData { it.toMutablePreferences().apply { this[unknown]="keep me"; this[bands]="1,2,3,4,5,4,3,2,1,0" } }
        val restarted = store(file)
        assertEquals("keep me", restarted.data.first()[unknown])
        restarted.updateData { it.toMutablePreferences().apply { this[stringPreferencesKey("new_feature")]="enabled" } }
        assertEquals("1,2,3,4,5,4,3,2,1,0", store(file).data.first()[bands])
        assertEquals("keep me", store(file).data.first()[unknown])
    }
}
