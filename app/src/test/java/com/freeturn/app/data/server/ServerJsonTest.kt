package com.freeturn.app.data.server

import com.freeturn.app.data.config.KcpProfile
import com.freeturn.app.data.config.ObfProfile
import com.freeturn.app.data.config.ProxyMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerJsonTest {

    @Test
    fun `relay selection and both links survive reload of legacy workspace profile`() {
        val link = "https://calls.myteam.mail.ru/join/WorkspaceInvite"
        val legacy = ServerJson.decodeList("""[{"id":"legacy","client":{"callLink":"$link"}}]""").single()
        assertEquals(true, legacy.client.usesWorkspace)
        val vk = legacy.client.selectWorkspace(false).withCallLink("https://vk.com/call/VkInvite")
        val decoded = ServerJson.decodeList(ServerJson.encodeList(listOf(legacy.copy(client = vk)))).single().client
        assertEquals(true, decoded.requiresVkAccount)
        assertEquals(vk.callLink, decoded.callLink)
        assertEquals(link, decoded.selectWorkspace(true).callLink)
        val workspace = decoded.selectWorkspace(true)
        val reloaded = ServerJson.decodeList(ServerJson.encodeList(listOf(legacy.copy(client = workspace)))).single().client
        assertEquals(true, reloaded.usesWorkspace)
        assertEquals(vk.callLink, reloaded.selectWorkspace(false).callLink)
    }

    @Test
    fun `bond persists and old profiles keep it disabled`() {
        val server = Server(name = "bond", client = ClientConfig(bond = true))
        val decoded = ServerJson.decodeList(ServerJson.encodeList(listOf(server))).single()
        assertEquals(true, decoded.client.bond)
        assertEquals(false, ServerJson.decodeList("""[{"id":"old","client":{}}]""").single().client.bond)
    }

    @Test
    fun `opts round trip keeps mode and arq`() {
        val srv = Server(
            name = "s",
            opts = ServerOpts(
                proxyMode = ProxyMode.TCP,
                kcp = KcpProfile.MOBILE
            )
        )
        val decoded = ServerJson.decodeList(ServerJson.encodeList(listOf(srv))).single()
        assertEquals(ProxyMode.TCP, decoded.opts.proxyMode)
        assertEquals(KcpProfile.MOBILE, decoded.opts.kcp)
    }

    @Test
    fun `snapshot without mode and kcp falls back to defaults`() {
        val raw = """[{"id":"1","name":"s","opts":{"obfProfile":"none","obfKey":""}}]"""
        val decoded = ServerJson.decodeList(raw).single()
        assertEquals(ProxyMode.UDP, decoded.opts.proxyMode)
        assertEquals(KcpProfile.DEFAULT, decoded.opts.kcp)
    }

    @Test
    fun `obf timing round trip and clamp`() {
        val srv = Server(name = "s", opts = ServerOpts(obfTimingMs = 20))
        assertEquals(20, ServerJson.decodeList(ServerJson.encodeList(listOf(srv))).single().opts.obfTimingMs)

        val raw = """[{"id":"1","name":"s","opts":{"obfTimingMs":9000}}]"""
        assertEquals(
            ObfProfile.TIMING_MAX,
            ServerJson.decodeList(raw).single().opts.obfTimingMs
        )
    }

    @Test
    fun `unknown mode falls back to udp`() {
        val raw = """[{"id":"1","name":"s","opts":{"proxyMode":"quic"}}]"""
        assertEquals(ProxyMode.UDP, ServerJson.decodeList(raw).single().opts.proxyMode)
    }
}
