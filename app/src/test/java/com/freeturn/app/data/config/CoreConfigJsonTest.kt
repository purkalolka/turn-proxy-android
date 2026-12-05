package com.freeturn.app.data.config

import com.freeturn.app.data.server.ServerOpts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Схему JSON декодирует Go со `DisallowUnknownFields`: рассинхрон имён полей
 * ловится только здесь или на первом старте ядра.
 */
class CoreConfigJsonTest {

    private val base = ClientConfig(
        serverAddress = "1.2.3.4:56000",
        vkLink = "https://vk.com/x",
        clientId = "0123456789abcdef0123456789abcdef",
    )

    private fun parse(cfg: ClientConfig, srv: ServerOpts = ServerOpts(), carrierDns: String? = null) =
        Json.parseToJsonElement(cfg.toCoreJson(srv, carrierDns)).jsonObject

    @Test
    fun relaySelectionRestoresEachLinkAndRoutesToItsProvider() {
        val vk = base.copy(callLink = "https://vk.com/call/VkInvite")
        val workspace = vk.selectWorkspace(true)
        assertEquals("", workspace.callLink)
        assertFalse(workspace.requiresVkAccount)
        assertEquals("workspace", parse(workspace)["provider"]!!.jsonPrimitive.content)

        val configured = workspace.withCallLink("https://calls.myteam.mail.ru/join/WorkspaceInvite")
        val restoredVk = configured.selectWorkspace(false)
        assertTrue(restoredVk.requiresVkAccount)
        assertEquals(vk.callLink, restoredVk.callLink)
        assertEquals(Provider.RELAY, parse(restoredVk)["provider"]!!.jsonPrimitive.content)
        assertEquals(configured.callLink, restoredVk.selectWorkspace(true).callLink)

        // Editing a link through the existing settings screen also updates the selection.
        assertTrue(configured.withCallLink(vk.callLink).requiresVkAccount)
        assertEquals(configured.callLink, restoredVk.withCallLink(configured.callLink).callLink)
    }

    @Test
    fun mapsFlatFields() {
        val o = parse(base)
        assertEquals("1.2.3.4:56000", o["peer"]!!.jsonPrimitive.content)
        assertEquals(Provider.VK, o["provider"]!!.jsonPrimitive.content)
        // Маршрутами рулит VpnService, подписок в приложении нет.
        assertEquals(false, o["routes"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("", o["subUrl"]!!.jsonPrimitive.content)
    }

    @Test
    fun workspaceInviteSelectsGuestProvider() {
        val workspace = base.copy(callLink = "https://calls.myteam.mail.ru/join/Test_Code-1")
        assertFalse(workspace.requiresVkAccount)
        assertEquals("workspace", parse(workspace)["provider"]!!.jsonPrimitive.content)
        val lookalike = workspace.copy(callLink = "https://calls.myteam.mail.ru.example/join/Test_Code-1")
        assertTrue(lookalike.requiresVkAccount)
        assertEquals(Provider.RELAY, parse(lookalike)["provider"]!!.jsonPrimitive.content)
        assertEquals(Provider.DIRECT, parse(workspace.copy(provider = Provider.DIRECT))["provider"]!!.jsonPrimitive.content)
    }

    @Test
    fun ownClientIdFillsBlank() {
        val o = parse(base.copy(clientId = ""), carrierDns = null)
        assertEquals("", o["clientId"]!!.jsonPrimitive.content)

        val own = base.copy(clientId = "").toCoreJson(ServerOpts(), null, "ffffffffffffffffffffffffffffffff")
        assertTrue(own.contains("ffffffffffffffffffffffffffffffff"))
    }

    @Test
    fun tunnelCarriesWgConfig() {
        val wg = base.copy(
            tunnelTransport = TunnelTransport.WIREGUARD,
            wireGuardConfig = "[Interface]\nAddress = 10.8.0.2/32\n",
        )
        val tunnel = parse(wg)["tunnel"]!!.jsonObject
        assertEquals("wg", tunnel["mode"]!!.jsonPrimitive.content)
        assertEquals(ClientConfig.WG_MTU, tunnel["mtu"]!!.jsonPrimitive.content.toInt())
    }

    // Лишний ключ в proxy валит старт ядра (DisallowUnknownFields), а не тест схемы.
    @Test
    fun proxyHasModeAndListen() {
        val proxy = parse(base.copy(localPort = "127.0.0.1:9001"))["proxy"]!!.jsonObject
        assertEquals(setOf("mode", "listen"), proxy.keys)
        assertEquals(ProxyMode.UDP, proxy["mode"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1:9001", proxy["listen"]!!.jsonPrimitive.content)
    }

    // В udp ядро отвергает любое отличие ARQ от своего дефолта - секции быть не должно.
    @Test
    fun kcpOnlyInTcpMode() {
        assertTrue(parse(base, ServerOpts(kcp = KcpProfile.MOBILE))["kcp"] == null)

        val tcp = parse(base, ServerOpts(proxyMode = ProxyMode.TCP, kcp = KcpProfile.MOBILE))
        assertEquals(ProxyMode.TCP, tcp["proxy"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        val kcp = tcp["kcp"]!!.jsonObject
        assertEquals(
            setOf("noDelay", "interval", "resend", "nc", "sndWnd", "rcvWnd", "mtu", "ackNoDelay"),
            kcp.keys
        )
        assertEquals(KcpProfile.MOBILE.interval, kcp["interval"]!!.jsonPrimitive.content.toInt())
        assertEquals(KcpProfile.MOBILE.ackNoDelay, kcp["ackNoDelay"]!!.jsonPrimitive.content.toBoolean())
    }

    // Встроенный туннель гонит датаграммы: tcp-режим при нём ядро бы отвергло.
    @Test
    fun tunnelForcesUdpMode() {
        val wg = base.copy(
            tunnelTransport = TunnelTransport.WIREGUARD,
            wireGuardConfig = "[Interface]\nAddress = 10.8.0.2/32\n",
        )
        val o = parse(wg, ServerOpts(proxyMode = ProxyMode.TCP))
        assertEquals(ProxyMode.UDP, o["proxy"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertTrue(o["kcp"] == null)
    }

    @Test
    fun manualDnsWinsOverCarrier() {
        val o = parse(base.copy(customDns = "1.1.1.1, 8.8.8.8"), carrierDns = "192.168.0.1")
        val servers = o["dns"]!!.jsonObject["servers"].toString()
        assertTrue(servers.contains("1.1.1.1"))
        assertTrue(servers.contains("8.8.8.8"))
        assertTrue(!servers.contains("192.168.0.1"))
    }

    @Test
    fun carrierDnsOnlyWhenSwitchOn() {
        val on = parse(base.copy(useCarrierDns = true), carrierDns = "192.168.0.1")
        assertTrue(on["dns"]!!.jsonObject["servers"].toString().contains("192.168.0.1"))

        val off = parse(base.copy(useCarrierDns = false), carrierDns = "192.168.0.1")
        assertEquals("[]", off["dns"]!!.jsonObject["servers"].toString())
    }

    @Test
    fun obfNeedsValidKey() {
        val srv = ServerOpts(obfProfile = ObfProfile.RTPOPUS, obfKey = "short")
        val obf = parse(base, srv)["obf"]!!.jsonObject
        assertEquals(ObfProfile.NONE, obf["profile"]!!.jsonPrimitive.content)
        assertEquals("", obf["key"]!!.jsonPrimitive.content)

        val key = "a".repeat(64)
        val ok = parse(base, ServerOpts(obfProfile = ObfProfile.RTPOPUS, obfKey = key))["obf"]!!.jsonObject
        assertEquals(ObfProfile.RTPOPUS, ok["profile"]!!.jsonPrimitive.content)
        assertEquals(key, ok["key"]!!.jsonPrimitive.content)
    }

    // Пейсинг без профиля ядро отвергает - и с невалидным ключом профиль тоже гаснет.
    @Test
    fun obfTimingNeedsProfile() {
        val key = "a".repeat(64)
        val on = parse(base, ServerOpts(obfProfile = ObfProfile.RTPOPUS, obfKey = key, obfTimingMs = 20))
        assertEquals(20, on["obf"]!!.jsonObject["timingMs"]!!.jsonPrimitive.content.toInt())

        val off = parse(base, ServerOpts(obfTimingMs = 20))
        assertEquals(0, off["obf"]!!.jsonObject["timingMs"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun magicTurnOnlyWithSwitch() {
        val off = parse(base.copy(magicTurn = "turn.example:3478"))["turn"]!!.jsonObject
        assertEquals("", off["host"]!!.jsonPrimitive.content)

        val on = parse(base.copy(magicSwitch = true, magicTurn = "turn.example:3478"))["turn"]!!.jsonObject
        assertEquals("turn.example:3478", on["host"]!!.jsonPrimitive.content)
    }

    @Test
    fun vkBlockMatchesCoreSchemaWithoutCaptchaFields() {
        val vk = parse(base)["vk"]!!.jsonObject
        assertEquals(setOf("links", "streamsPerCred", "platform"), vk.keys)
        assertEquals(CoreConfigJson.PLATFORM_MOBILE, vk["platform"]!!.jsonPrimitive.content)
    }

    @Test
    fun nonPositiveCountsFallBackToDefaults() {
        val o = parse(base.copy(threads = 0, streamsPerCred = 0))
        assertEquals(
            ClientConfig.DEFAULT_THREADS,
            o["turn"]!!.jsonObject["n"]!!.jsonPrimitive.content.toInt()
        )
        assertEquals(
            ClientConfig.DEFAULT_STREAMS_PER_CRED,
            o["vk"]!!.jsonObject["streamsPerCred"]!!.jsonPrimitive.content.toInt()
        )
    }
}
