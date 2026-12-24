package com.rubleuskia.foreignlanguagelearner.fixtures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveTestSessionTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun theSessionFileIsReadOnce() {
        val file = temporary.newFile(LiveTestSession.FILE_NAME)
        file.writeText("""{"access_token":"access","refresh_token":"refresh","expires_at":1798146000}""")
        assertEquals(LiveTestSession.Tokens("access", "refresh", 1_798_146_000), LiveTestSession.take(file))
        assertFalse(file.exists())
        assertNull(LiveTestSession.take(file))
    }
}
