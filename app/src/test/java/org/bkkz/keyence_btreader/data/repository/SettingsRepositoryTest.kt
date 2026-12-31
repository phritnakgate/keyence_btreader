package org.bkkz.keyence_btreader.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.model.AppSettings
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private suspend fun TestScope.withStore(block: suspend (SettingsRepository) -> Unit) {
        val job = Job(coroutineContext[Job])
        try {
            val store =
                PreferenceDataStoreFactory.create(scope = CoroutineScope(coroutineContext + job)) {
                    folder.root.resolve("settings.preferences_pb")
                }
            block(SettingsRepository(store))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun freshInstallDefaultsToKeyence() =
        runTest {
            withStore { assertEquals(InputMode.KEYENCE, it.settings.first().inputMode) }
        }

    @Test
    fun lastModeSurvivesReopeningTheStore() =
        runTest {
            withStore { it.setInputMode(InputMode.MANUAL) }
            withStore {
                assertEquals(InputMode.MANUAL, it.settings.first().inputMode)
                it.setInputMode(InputMode.KEYENCE)
            }
            withStore { assertEquals(InputMode.KEYENCE, it.settings.first().inputMode) }
        }

    @Test
    fun modeAndMqttSettingsDoNotOverwriteEachOther() =
        runTest {
            val config =
                MqttConfig(
                    enabled = true,
                    host = "broker.example",
                    port = 8883,
                    topic = "test/barcode",
                    clientId = "reader-1",
                    authType = MqttAuthType.ACCESS_TOKEN,
                    useTls = true,
                    qos = 0,
                    keepAliveSeconds = 30,
                    connectionTimeoutSeconds = 5,
                )
            withStore {
                it.setInputMode(InputMode.MANUAL)
                it.setMqttConfig(config)
                assertEquals(AppSettings(InputMode.MANUAL, config), it.settings.first())
                it.setInputMode(InputMode.KEYENCE)
            }
            withStore { assertEquals(AppSettings(InputMode.KEYENCE, config), it.settings.first()) }
        }
}
