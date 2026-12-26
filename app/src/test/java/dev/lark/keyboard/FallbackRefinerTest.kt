package dev.lark.keyboard

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackRefinerTest {
    private val pack = Lang.pack
    @org.junit.Before fun english() { Lang.pack = null }
    @org.junit.After fun back() { Lang.pack = pack }

    private class Fake(val answer: () -> String) : Refiner {
        var calls = 0
        override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String { calls++; return answer() }
    }
    private var now = 0L
    private val outage = FallbackRefiner.Outage { now }
    private val phone = Fake { "phone" }
    private fun engine(remote: Refiner, local: Refiner? = phone) = FallbackRefiner("Cloud", remote, { local?.let { "Gemma" to it } }, outage)

    @Test
    fun theRemoteEngineComesFirst() = runBlocking {
        assertEquals("cloud", engine(Fake { "cloud" }).refine("hi"))
        assertEquals(0, phone.calls)
        assertNull(outage.takeNote())
    }

    @Test
    fun thePhoneStepsInAndIsKeptForAWhile() = runBlocking {
        val cloud = Fake { throw RefineException("Couldn't reach Cloud.") }
        val both = engine(cloud)
        assertEquals("phone", both.refine("hi"))
        assertEquals("Couldn't reach Cloud. Used Gemma on your phone.", outage.takeNote())
        assertEquals("phone", both.refine("hi"))
        assertEquals("not asked again yet", 1, cloud.calls)
        assertNull("said once", outage.takeNote())
        now += 3 * 60 * 1000
        both.refine("hi")
        assertEquals("asked again later", 2, cloud.calls)
    }

    @Test
    fun withoutAPhoneEngineTheErrorStands() = runBlocking {
        val e = runCatching { engine(Fake { throw RefineException("Couldn't reach Cloud.") }, local = null).refine("hi") }.exceptionOrNull()
        assertEquals("Couldn't reach Cloud.", e?.message)
        val both = runCatching { engine(Fake { throw RefineException("Couldn't reach Cloud.") }, Fake { error("no memory") }).refine("hi") }.exceptionOrNull()
        assertTrue(both is RefineException && both.message == "Couldn't reach Cloud.")
    }
}
