package org.bkkz.keyence_btreader.data.model

import org.bkkz.keyence_btreader.data.model.MqttConfigValidator.Field
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttConfigValidatorTest {
    private val valid = MqttConfig(enabled = true, host = "broker.example", topic = "demo/one", readerId = "TEST-01")

    private fun errors(
        config: MqttConfig,
        credentials: MqttCredentials = MqttCredentials(),
    ) = MqttConfigValidator.errors(config, credentials)

    @Test
    fun anonymousBrokerAllowsCustomTopicsAndAllQosLevels() {
        for (qos in 0..2) assertTrue(errors(valid.copy(qos = qos)).isEmpty())
        assertTrue(errors(valid.copy(host = "10.111.3.20", port = 1, keepAliveSeconds = 0)).isEmpty())
        assertTrue(errors(valid.copy(host = "2001:db8::1", port = 65535, keepAliveSeconds = 65535)).isEmpty())
    }

    @Test
    fun disabledAllowsIncompleteSettings() {
        assertTrue(errors(MqttConfig(authType = MqttAuthType.ACCESS_TOKEN)).isEmpty())
        assertEquals(setOf(Field.HOST, Field.TOPIC, Field.READER_ID), errors(MqttConfig(enabled = true)))
    }

    @Test
    fun rejectsInvalidHostsAndTopics() {
        for (host in listOf("mqtt://example", "a/b", "host:1883", "bad host", "a?b", "a@b", "a#b")) {
            assertEquals(host, setOf(Field.HOST), errors(valid.copy(host = host)))
        }
        for (topic in listOf("+", "a/#", "a\nb", "a\r", "a\u0000b")) {
            assertEquals(setOf(Field.TOPIC), errors(valid.copy(topic = topic)))
        }
    }

    @Test
    fun returnsAllInvalidNumericFields() {
        for (port in listOf(0, 65536)) {
            val config = valid.copy(port = port, qos = 3, keepAliveSeconds = 65536, connectionTimeoutSeconds = 0)
            assertEquals(setOf(Field.PORT, Field.QOS, Field.KEEP_ALIVE, Field.TIMEOUT), errors(config))
        }
    }

    @Test
    fun requiresOnlySelectedCredentials() {
        val token = valid.copy(authType = MqttAuthType.ACCESS_TOKEN)
        val user = valid.copy(authType = MqttAuthType.USERNAME_PASSWORD)
        val login = MqttCredentials(username = "demo", password = "pass")
        val access = MqttCredentials(token = "test-token")
        assertEquals(setOf(Field.TOKEN), errors(token, login))
        assertEquals(setOf(Field.USERNAME, Field.PASSWORD), errors(user, access))
        assertTrue(errors(token, access).isEmpty())
        assertTrue(errors(user, login).isEmpty())
    }
}
