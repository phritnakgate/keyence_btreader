package org.bkkz.keyence_btreader.data.transport.mqtt

import com.hivemq.client.mqtt.datatypes.MqttQos
import org.bkkz.keyence_btreader.data.model.MqttConfig
import org.bkkz.keyence_btreader.data.model.MqttCredentials
import org.bkkz.keyence_btreader.utils.MqttAuthType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class HiveMqttSessionTest {
    private val config = MqttConfig(topic = "test/example", keepAliveSeconds = 37)
    private val credentials = MqttCredentials("reader", "ทดสอบ", "dummy-token")

    private fun connect(auth: MqttAuthType) = HiveMqttSession(config.copy(authType = auth)) {}.connectMessage(credentials)

    @Test fun anonymousConnectionOmitsAllCredentials() {
        val request = connect(MqttAuthType.NONE)
        assertFalse(request.simpleAuth.isPresent)
        assertTrue(request.isCleanSession)
        assertEquals(37, request.keepAlive)
    }

    @Test fun tokenIsUsernameWithoutPassword() {
        val auth = connect(MqttAuthType.ACCESS_TOKEN).simpleAuth.get()
        assertEquals(credentials.token, auth.username.toString())
        assertFalse(auth.password.isPresent)
    }

    @Test fun passwordUsesUtf8() {
        val auth = connect(MqttAuthType.USERNAME_PASSWORD).simpleAuth.get()
        assertEquals(credentials.username, auth.username.toString())
        assertEquals(ByteBuffer.wrap(credentials.password.toByteArray()), auth.password.get())
    }

    @Test fun publishesConfiguredQosAndTopicWithoutRetain() {
        val bytes = "TEST".toByteArray()
        for (qos in 0..2) {
            val message = HiveMqttSession(config.copy(qos = qos)) {}.publishMessage(bytes)
            assertEquals(config.topic, message.topic.toString())
            assertEquals(MqttQos.fromCode(qos), message.qos)
            assertArrayEquals(bytes, message.payloadAsBytes)
            assertFalse(message.isRetain)
        }
    }
}
