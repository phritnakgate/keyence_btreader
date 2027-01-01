package org.bkkz.keyence_btreader.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.bkkz.keyence_btreader.data.model.AppSettings
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.data.security.CredentialCipher
import org.bkkz.keyence_btreader.utils.InputMode
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class SettingsRepositoryTest {
    private val key = KeyGenerator.getInstance("AES").generateKey()

    @get:Rule
    val folder = TemporaryFolder()

    private suspend fun TestScope.withStore(block: suspend (SettingsRepository) -> Unit) {
        val job = Job(coroutineContext[Job])
        try {
            val store =
                PreferenceDataStoreFactory.create(scope = CoroutineScope(coroutineContext + job)) {
                    folder.root.resolve("settings.preferences_pb")
                }
            block(SettingsRepository(store, CredentialCipher { key }))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun onlyMqttEditsChangeConnectionAndCredentialsStayBoundToTheirSnapshot() =
        runTest {
            withStore { repository ->
                val config =
                    MqttConfig(enabled = true, host = "test.invalid", topic = "test", readerId = "R", authType = MqttAuthType.ACCESS_TOKEN)
                repository.setMqttConfig(config, MqttCredentials(token = "first"))
                val seen = mutableListOf<MqttConnectionSettings>()
                val observer = launch { repository.mqttConnections.collect { seen.add(it) } }
                try {
                    kotlinx.coroutines.yield()
                    repository.setInputMode(InputMode.MANUAL)
                    repository.setMqttConfig(config, MqttCredentials(token = "second"))
                    kotlinx.coroutines.yield()
                    assertEquals(listOf("first", "second"), seen.map { it.loadCredentials().token })
                } finally {
                    observer.cancelAndJoin()
                }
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
                    readerId = "C-01",
                    clientId = "reader-1",
                    authType = MqttAuthType.ACCESS_TOKEN,
                    useTls = true,
                    qos = 0,
                    keepAliveSeconds = 30,
                    connectionTimeoutSeconds = 5,
                )
            withStore {
                it.setInputMode(InputMode.MANUAL)
                it.setMqttConfig(config, MqttCredentials(token = "demo-token"))
                assertEquals(AppSettings(InputMode.MANUAL, config), it.settings.first())
                it.setInputMode(InputMode.KEYENCE)
            }
            withStore { assertEquals(AppSettings(InputMode.KEYENCE, config), it.settings.first()) }
        }

    @Test
    fun onlyActiveCredentialsSurviveReopeningAndNoneClearsThem() =
        runTest {
            val all = MqttCredentials("demo-username", " password with spaces ", "demo-secret-token")
            val config = MqttConfig(enabled = true, host = "broker.example", topic = "demo", readerId = " TEST-01 ")
            withStore { it.setMqttConfig(config.copy(authType = MqttAuthType.USERNAME_PASSWORD), all) }
            withStore {
                assertEquals(all.copy(token = ""), it.loadCredentials())
                assertEquals(
                    "TEST-01",
                    it.settings
                        .first()
                        .mqtt.readerId,
                )
                val disk =
                    folder.root
                        .resolve("settings.preferences_pb")
                        .readBytes()
                        .decodeToString()
                assertFalse(disk.contains(all.username) || disk.contains(all.password))
                it.setMqttConfig(config.copy(authType = MqttAuthType.ACCESS_TOKEN), all)
            }
            withStore {
                assertEquals(MqttCredentials(token = all.token), it.loadCredentials())
                assertFalse(
                    folder.root
                        .resolve("settings.preferences_pb")
                        .readBytes()
                        .decodeToString()
                        .contains(all.token),
                )
                assertFalse(all.toString().contains(all.token))
                it.setMqttConfig(config, all)
            }
            withStore { assertEquals(MqttCredentials(), it.loadCredentials()) }
        }

    @Test
    fun invalidSaveDoesNotOverwriteExistingValues() =
        runTest {
            val config = MqttConfig(enabled = true, host = "broker.example", topic = "demo", readerId = "TEST-01")
            withStore {
                it.setMqttConfig(config)
                val result = runCatching { it.setMqttConfig(config.copy(authType = MqttAuthType.ACCESS_TOKEN)) }
                assertTrue(result.exceptionOrNull() is IllegalArgumentException)
                assertEquals(config, it.settings.first().mqtt)
            }
        }
}
