package app.kf.site

import kotlin.test.*

class SessionTest {
    @Test fun restoresOnlyPersistentSameSiteCookies() {
        val session = Session()
        session.receive(listOf("sample=one%2Btwo; Secure; Max-Age=3600; Path=/", "temp=x; Path=/",
            "other=y; Domain=example.org; Path=/", "gone=z; Max-Age=0"))
        assertEquals("sample=one%2Btwo; temp=x", session.header())
        val restored = Session()
        restored.restore(session.encode())
        assertEquals("sample=one%2Btwo", restored.header())
        restored.receive(listOf("sample=; Path=/; Max-Age=0"))
        assertEquals("", restored.header())
    }
}
