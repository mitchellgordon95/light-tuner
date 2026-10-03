package ai.mytextpal.tuner

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

/** The two things worth remembering between sessions: which tuning, and what A4 is. */
class Settings(private val dataStore: DataStore<Preferences>) {

    suspend fun tuning(): Tuning = Tunings.byId(dataStore.data.first()[TUNING])

    suspend fun setTuning(tuning: Tuning) {
        dataStore.edit { it[TUNING] = tuning.id }
    }

    suspend fun a4Hz(): Int = dataStore.data.first()[A4] ?: Notes.DEFAULT_A4_HZ.toInt()

    suspend fun setA4Hz(hz: Int) {
        dataStore.edit { it[A4] = hz }
    }

    companion object {
        private val TUNING = stringPreferencesKey("tuning")
        private val A4 = intPreferencesKey("a4")

        /** 440 first, then the common orchestral/early-music alternatives. */
        val A4_CHOICES = listOf(440, 441, 442, 443, 444, 432, 435, 438, 439)
    }
}
