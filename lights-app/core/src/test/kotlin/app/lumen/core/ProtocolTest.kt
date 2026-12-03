package app.lumen.core

import app.lumen.core.govee.GoveeLan
import app.lumen.core.govee.GoveeProvider
import app.lumen.core.hub.LightsHub
import app.lumen.core.hub.PhoneboxImport
import app.lumen.core.model.ColorMath
import app.lumen.core.model.ColorMode
import app.lumen.core.model.Credentials
import app.lumen.core.model.DeviceRef
import app.lumen.core.model.LightCommand
import app.lumen.core.model.Rgb
import app.lumen.core.net.HttpClient
import app.lumen.core.net.HttpResponse
import app.lumen.core.tplink.KlapSession
import app.lumen.core.tplink.KlapTransport
import app.lumen.core.tplink.KlapVersion
import app.lumen.core.tplink.TpLinkDiscovery
import app.lumen.core.tplink.TpLinkProvider
import app.lumen.core.tplink.XorCipher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

class ProtocolTest {
    @Test
    fun xorRoundTripAndKnownPrefix() {
        val plain = """{"system":{"get_sysinfo":{}}}""".encodeToByteArray()
        val enc = XorCipher.encrypt(plain)
        // '{' (0x7b) xor 171 (0xab) = 0xd0, the well-known first byte of every Kasa request.
        assertEquals(0xd0.toByte(), enc[0])
        assertArrayEquals(plain, XorCipher.decrypt(enc))
    }

    /** A pretend Tapo/Kasa device implementing the server side of KLAP v2, to run the real client against. */
    private class FakeKlapDevice(user: String, pass: String, val version: KlapVersion = KlapVersion.V2) : HttpClient {
        val auth = version.authHash(user, pass)
        val remote = ByteArray(16).also(SecureRandom()::nextBytes)
        var local: ByteArray? = null
        var session: KlapSession? = null
        val received = mutableListOf<String>()

        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResponse {
            val path = url.substringAfter("/app")
            return when {
                path == "/handshake1" -> {
                    local = body!!
                    HttpResponse(200, mapOf("Set-Cookie" to listOf("TP_SESSIONID=abc;TIMEOUT=86400")), remote + version.serverHash(body, remote, auth))
                }
                path == "/handshake2" -> {
                    assertEquals("TP_SESSIONID=abc", headers["Cookie"])
                    assertArrayEquals(version.clientHash(local!!, remote, auth), body)
                    session = KlapSession(local!!, remote, auth)
                    HttpResponse(200, emptyMap(), ByteArray(0))
                }
                path.startsWith("/request?seq=") -> {
                    val seq = path.substringAfter("=").toInt()
                    val req = session!!.decryptRequest(body!!, seq).decodeToString()
                    received += req
                    val answer = if ("get_device_info" in req) {
                        """{"error_code":0,"result":{"device_on":true,"brightness":42,"hue":120,"saturation":100,"color_temp":0,"color_temp_range":[2500,6500],"nickname":"RGVzayBsYW1w"}}"""
                    } else {
                        """{"error_code":0}"""
                    }
                    HttpResponse(200, emptyMap(), session!!.encryptResponse(answer.encodeToByteArray(), seq))
                }
                else -> HttpResponse(404, emptyMap(), ByteArray(0))
            }
        }
    }

    @Test
    fun klapV2HandshakeAndTapoRead() = runTest {
        val device = FakeKlapDevice("Me@Example.com", "secret")
        val provider = TpLinkProvider(http = device)
        val ref = DeviceRef.TpLink("192.168.1.9", transport = "klap", smart = true)
        val creds = Credentials(tplinkUsername = "Me@Example.com", tplinkPassword = "secret")
        val snap = provider.read(ref, creds)
        assertTrue(snap.state.on)
        assertEquals(42, snap.state.brightness)
        assertEquals(ColorMode.COLOR, snap.state.mode)
        assertEquals("Desk lamp", snap.name)
        assertEquals(2500, snap.capabilities!!.minKelvin)

        provider.send(ref, LightCommand.Temperature(3000), creds)
        val sent = Json.parseToJsonElement(device.received.last()).jsonObject
        assertEquals("set_device_info", sent["method"]!!.jsonPrimitive.content)
        assertEquals(3000, sent["params"]!!.jsonObject["color_temp"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun klapV1IsRecognisedToo() = runTest {
        val device = FakeKlapDevice("a@b.c", "pw", KlapVersion.V1)
        val t = KlapTransport("h", device, { "a@b.c" to "pw" })
        val out = t.send("""{"method":"get_device_info"}""")
        assertTrue("device_on" in out)
    }

    @Test(expected = app.lumen.core.net.AuthException::class)
    fun klapWrongPasswordIsAnAuthError() = runTest {
        val device = FakeKlapDevice("a@b.c", "right")
        KlapTransport("h", device, { "a@b.c" to "wrong" }).send("{}")
    }

    @Test
    fun kasaBulbSysinfoAndCommands() {
        val info = Json.parseToJsonElement(
            """{"alias":"Lamp","model":"KL130(US)","mic_type":"IOT.SMARTBULB","is_dimmable":1,"is_color":1,"is_variable_color_temp":1,
               "light_state":{"on_off":0,"dft_on_state":{"mode":"normal","hue":0,"saturation":0,"color_temp":2700,"brightness":35}}}""",
        ).jsonObject
        val snap = TpLinkProvider.parseIot(info)
        assertFalse(snap.state.on)
        assertEquals(35, snap.state.brightness)
        assertEquals(2700, snap.state.kelvin)
        assertEquals(9000, snap.capabilities!!.maxKelvin)
        assertEquals(TpLinkProvider.IotKind.BULB, TpLinkProvider.iotKind(info))
        val req = TpLinkProvider.iotRequest(TpLinkProvider.IotKind.BULB, LightCommand.Color(Rgb(255, 0, 0)))
        val state = Json.parseToJsonElement(req).jsonObject["smartlife.iot.smartbulb.lightingservice"]!!.jsonObject["transition_light_state"]!!.jsonObject
        assertEquals("0", state["hue"]!!.jsonPrimitive.content)
        assertEquals("100", state["saturation"]!!.jsonPrimitive.content)
        assertEquals(
            """{"system":{"set_relay_state":{"state":0}}}""",
            TpLinkProvider.iotRequest(TpLinkProvider.IotKind.PLUG, LightCommand.Power(false)),
        )
    }

    @Test
    fun discoveryReplies() {
        val legacy = XorCipher.encrypt("""{"system":{"get_sysinfo":{"alias":"x","model":"HS100(US)","type":"IOT.SMARTPLUGSWITCH","mac":"AA-BB-CC-DD-EE-FF","relay_state":1}}}""".encodeToByteArray())
        val a = TpLinkDiscovery.parseLegacy("10.0.0.2", legacy)!!
        assertEquals("aa:bb:cc:dd:ee:ff", a.mac)
        assertEquals("xor", a.transport)
        val body = """{"error_code":0,"result":{"device_type":"SMART.TAPOBULB","device_model":"L530E(EU)","ip":"10.0.0.3","mac":"11-22-33-44-55-66","mgt_encrypt_schm":{"encrypt_type":"KLAP","http_port":80,"lv":2}}}"""
        val b = TpLinkDiscovery.parseNew("10.0.0.3", ByteArray(16) + body.encodeToByteArray())!!
        assertEquals("klap", b.transport)
        assertTrue(b.smart)
    }

    @Test
    fun goveeCloudParsing() {
        val dev = Json.parseToJsonElement(
            """{"sku":"H6159","device":"AA:BB","deviceName":"Desk strip","type":"devices.types.light","capabilities":[
              {"type":"devices.capabilities.on_off","instance":"powerSwitch"},
              {"type":"devices.capabilities.range","instance":"brightness","parameters":{"range":{"min":1,"max":100}}},
              {"type":"devices.capabilities.color_setting","instance":"colorRgb"},
              {"type":"devices.capabilities.color_setting","instance":"colorTemperatureK","parameters":{"range":{"min":2000,"max":9000}}}]}""",
        ).jsonObject
        val d = GoveeProvider.parseDevice(dev)!!
        assertEquals("Desk strip", d.name)
        assertTrue(d.capabilities.color)
        assertEquals(9000, d.capabilities.maxKelvin)

        val state = Json.parseToJsonElement(
            """{"code":200,"payload":{"capabilities":[
              {"instance":"online","state":{"value":true}},{"instance":"powerSwitch","state":{"value":1}},
              {"instance":"brightness","state":{"value":64}},{"instance":"colorRgb","state":{"value":16711680}},
              {"instance":"colorTemperatureK","state":{"value":0}}]}}""",
        ).jsonObject
        val s = GoveeProvider.parseState(state)
        assertTrue(s.state.on)
        assertEquals(Rgb(255, 0, 0), s.state.color)
        assertEquals(ColorMode.COLOR, s.state.mode)
    }

    @Test
    fun goveeLanMessages() {
        val (cmd, data) = GoveeLan.encode(LightCommand.Color(Rgb(1, 2, 3)))
        assertEquals("colorwc", cmd)
        assertEquals("0", data["colorTemInKelvin"]!!.jsonPrimitive.content)
        val st = GoveeLan.decodeStatus(Json.parseToJsonElement("""{"onOff":1,"brightness":20,"color":{"r":0,"g":0,"b":0},"colorTemInKelvin":3000}""").jsonObject)
        assertEquals(ColorMode.WHITE, st.mode)
        assertEquals(3000, st.kelvin)
    }

    @Test
    fun colourMath() {
        val hsv = ColorMath.rgbToHsv(Rgb(255, 90, 0))
        assertEquals(21, hsv.hue)
        assertEquals(Rgb(255, 0, 0), ColorMath.hsvToRgb(0f, 1f, 1f))
        val warm = ColorMath.kelvinToRgb(2700)
        assertTrue(warm.r > warm.b)
    }

    @Test
    fun coalesceKeepsNewestOfEachKind() {
        val out = LightsHub.coalesce(
            listOf(
                LightCommand.Brightness(10), LightCommand.Brightness(20), LightCommand.Color(Rgb(1, 1, 1)),
                LightCommand.Temperature(3000), LightCommand.Brightness(30),
            ),
        )
        assertEquals(listOf(LightCommand.Temperature(3000), LightCommand.Brightness(30)), out)
        assertEquals(listOf(LightCommand.Power(false)), LightsHub.coalesce(listOf(LightCommand.Brightness(50), LightCommand.Power(false))))
        assertEquals(
            listOf(LightCommand.Power(true), LightCommand.Brightness(5)),
            LightsHub.coalesce(listOf(LightCommand.Power(false), LightCommand.Power(true), LightCommand.Brightness(5))),
        )
    }

    @Test
    fun importsThePhoneboxLightsExample() {
        val example = File("../../extras/phonebox-lights/config.example.json").takeIf { it.exists() }
            ?: File("../extras/phonebox-lights/config.example.json")
        val r = PhoneboxImport.parse(example.readText())
        assertEquals(4, r.config.lights.size)
        assertEquals(listOf("Office", "Living"), r.config.rooms.map { it.name })
        assertEquals(null, r.credentials.goveeApiKey) // the placeholder isn't a key
        val movie = r.config.scenes.first { it.name == "Movie" }
        val strip = movie.steps.first { it.lightId == "govee:11:22:33:44:55:66:77:88" }
        assertEquals(Rgb.parse("#ff5a00"), strip.color)
        assertEquals(20, strip.brightness)
        val bedtime = r.config.scenes.first { it.name == "Bedtime" }
        assertEquals(4, bedtime.steps.count { !it.on })
        assertEquals("room-office", r.config.lights.first { it.name == "Desk" }.roomId)
    }
}
