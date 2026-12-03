package app.lumen.core

import app.lumen.core.appliance.ApplianceStatus
import app.lumen.core.appliance.HomeConnectClient
import app.lumen.core.appliance.OperationState
import app.lumen.core.net.HttpClient
import app.lumen.core.net.HttpResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeConnectTest {
    private class FakeHc : HttpClient {
        val calls = mutableListOf<String>()
        var approved = false

        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResponse {
            val path = url.substringAfter(".com")
            calls += "$method $path"
            fun ok(json: String) = HttpResponse(200, emptyMap(), json.encodeToByteArray())
            return when {
                path == "/security/oauth/device_authorization" -> ok(
                    """{"device_code":"dc","user_code":"ABCD-1234","verification_uri":"https://verify","expires_in":300,"interval":1}""",
                )
                path == "/security/oauth/token" -> {
                    val form = body!!.decodeToString()
                    when {
                        "device_code" in form && !approved -> HttpResponse(400, emptyMap(), """{"error":"authorization_pending"}""".encodeToByteArray())
                        else -> ok("""{"access_token":"at","refresh_token":"rt","expires_in":86400}""")
                    }
                }
                path.endsWith("/homeappliances") -> ok(
                    """{"data":{"homeappliances":[{"haId":"SIEMENS-SN1","name":"Dishwasher","type":"Dishwasher","brand":"SIEMENS","enumber":"SN65","connected":true}]}}""",
                )
                path.endsWith("/status") -> ok(
                    """{"data":{"status":[
                      {"key":"BSH.Common.Status.OperationState","value":"BSH.Common.EnumType.OperationState.Run"},
                      {"key":"BSH.Common.Status.DoorState","value":"BSH.Common.EnumType.DoorState.Closed"},
                      {"key":"BSH.Common.Status.RemoteControlStartAllowed","value":false}]}}""",
                )
                path.endsWith("/settings") -> ok("""{"data":{"settings":[{"key":"BSH.Common.Setting.PowerState","value":"BSH.Common.EnumType.PowerState.On"}]}}""")
                path.endsWith("/programs/active") && method == "GET" -> ok(
                    """{"data":{"key":"Dishcare.Dishwasher.Program.Eco50","options":[
                      {"key":"BSH.Common.Option.RemainingProgramTime","value":5400,"unit":"seconds"},
                      {"key":"BSH.Common.Option.ProgramProgress","value":40},
                      {"key":"Dishcare.Dishwasher.Option.HalfLoad","value":true}]}}""",
                )
                path.endsWith("/programs/active") && method == "PUT" -> HttpResponse(204, emptyMap(), ByteArray(0))
                else -> HttpResponse(404, emptyMap(), ByteArray(0))
            }
        }
    }

    @Test
    fun deviceFlowThenStatus() = runTest {
        val http = FakeHc()
        var saved: String? = null
        val c = HomeConnectClient(http)
        c.onRefreshToken = { saved = it }
        c.config = HomeConnectClient.Config("client", null, simulator = false, refreshToken = null)

        val auth = c.startDeviceAuthorization()
        assertEquals("ABCD-1234", auth.userCode)
        assertFalse(c.pollDeviceToken(auth))
        http.approved = true
        assertTrue(c.pollDeviceToken(auth))
        assertEquals("rt", saved)

        val appliances = c.appliances()
        assertEquals("SIEMENS-SN1", appliances.single().haId)
        val s = c.status("SIEMENS-SN1")
        assertEquals(OperationState.RUN, s.operation)
        assertEquals(true, s.power)
        assertEquals(false, s.doorOpen)
        assertFalse(s.remoteStartAllowed)
        assertEquals("Dishcare.Dishwasher.Program.Eco50", s.activeProgram)
        assertEquals(5400L, s.remainingSeconds)
        assertEquals(40, s.progressPercent)
        assertEquals(JsonPrimitive(true), s.options["Dishcare.Dishwasher.Option.HalfLoad"])

        c.start("SIEMENS-SN1", "Dishcare.Dishwasher.Program.Quick45", mapOf("Dishcare.Dishwasher.Option.ExtraDry" to JsonPrimitive(true)))
        assertTrue(http.calls.last().startsWith("PUT /api/homeappliances/SIEMENS-SN1/programs/active"))
    }

    @Test
    fun eventsUpdateStatus() {
        val items = Json.parseToJsonElement(
            """[{"key":"Dishcare.Dishwasher.Event.RinseAidNearlyEmpty","value":"BSH.Common.EnumType.EventPresentState.Present"},
                {"key":"BSH.Common.Status.OperationState","value":"BSH.Common.EnumType.OperationState.Finished"}]""",
        ).jsonArray.map { it.jsonObject }
        val s = ApplianceStatus(operation = OperationState.RUN, remainingSeconds = 60, activeProgram = "x").withItems(items)
        assertEquals(OperationState.FINISHED, s.operation)
        assertEquals(100, s.progressPercent)
        assertEquals("Rinse aid is running low", s.alerts.values.single())
        val cleared = s.withItems(
            Json.parseToJsonElement("""[{"key":"Dishcare.Dishwasher.Event.RinseAidNearlyEmpty","value":"BSH.Common.EnumType.EventPresentState.Off"}]""")
                .jsonArray.map { it.jsonObject },
        )
        assertTrue(cleared.alerts.isEmpty())
        assertEquals("Eco 50°", ApplianceStatus.pretty("Dishcare.Dishwasher.Program.Eco50"))
        assertEquals("Half Load", ApplianceStatus.pretty("Dishcare.Dishwasher.Option.HalfLoad"))
    }
}
