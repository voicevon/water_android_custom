package com.water.von

import com.water.von.utils.MqttClientIdGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttClientIdGeneratorTest {

    @Test
    fun defaultCustomClientId_hasRolePrefixAndValidLength() {
        val id = MqttClientIdGenerator.generate("wst_cus")
        assertTrue(id.startsWith("wst_cus_"))
        assertEquals(20, id.length)
        assertTrue(id.length <= MqttClientIdGenerator.MAX_CLIENT_ID_LENGTH)
        assertTrue(id.matches(Regex("^[A-Za-z0-9_-]{1,23}$")))
    }

    @Test
    fun legacyStoredClientId_stillAppendsUniqueSuffix() {
        val id1 = MqttClientIdGenerator.generate("wst_cus", "fixed_id")
        val id2 = MqttClientIdGenerator.generate("wst_cus", "fixed_id")
        assertNotEquals(id1, id2)
        assertTrue(id1.startsWith("fixed_id_"))
        assertTrue(id1.length <= MqttClientIdGenerator.MAX_CLIENT_ID_LENGTH)
    }

    @Test
    fun batchGeneration_hasZeroCollisions() {
        val generated = (1..1000).map { MqttClientIdGenerator.generate("wst_cus") }.toSet()
        assertEquals(1000, generated.size)
    }
}
