package com.dev.hearth

import com.dev.hearth.data.model.CriticalityKind
import com.dev.hearth.data.model.DiscoveryTarget
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.model.PortainerEndpointDto
import com.dev.hearth.data.model.PortainerStackDto
import com.dev.hearth.data.model.StackEnvDto
import com.dev.hearth.data.network.AdGuardClient
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.data.network.GlancesClient
import com.dev.hearth.data.network.LabHttp
import com.dev.hearth.data.network.LanScanner
import com.dev.hearth.data.network.OpenWrtUbusClient
import com.dev.hearth.data.network.PiholeV6Client
import com.dev.hearth.data.network.PortainerClient
import com.dev.hearth.data.network.RegistryUpdateChecker
import com.dev.hearth.ui.HearthFormat
import com.dev.hearth.ui.HearthViewModel
import kotlinx.coroutines.async
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer

class HearthCoreTest {
    @Test
    fun labHttpAllowsPrivateHttpAndBlocksPublicHttp() {
        assertTrue(LabHttp.isPrivateOrLocalHost("192.168.1.10"))
        assertTrue(LabHttp.isPrivateOrLocalHost("10.0.20.5"))
        assertTrue(LabHttp.isPrivateOrLocalHost("172.16.0.1"))
        assertTrue(LabHttp.isPrivateOrLocalHost("172.31.255.254"))
        assertTrue(LabHttp.isPrivateOrLocalHost("100.64.12.34"))
        assertTrue(LabHttp.isPrivateOrLocalHost("127.0.0.1"))
        assertTrue(LabHttp.isPrivateOrLocalHost("armbian.home.arpa"))
        assertTrue(LabHttp.isPrivateOrLocalHost("nas.ts.net"))
        assertFalse(LabHttp.isPrivateOrLocalHost("172.15.0.1"))
        assertFalse(LabHttp.isPrivateOrLocalHost("172.32.0.1"))
        assertFalse(LabHttp.isPrivateOrLocalHost("100.128.0.1"))
        assertFalse(LabHttp.isPrivateOrLocalHost("8.8.8.8"))
        assertFalse(LabHttp.isPrivateOrLocalHost("example.com"))

        assertEquals("http://192.168.10.2:9000", LabHttp.normalizeBaseUrl("http://192.168.10.2:9000/"))
        assertEquals("https://example.com", LabHttp.normalizeBaseUrl("https://example.com/"))
        assertEquals("http://192.168.1.1/ubus", LabHttp.normalizeUbusUrl("http://192.168.1.1/"))

        assertThrowsIo { LabHttp.parseApiUri("http://example.com/api") }
        assertThrowsIo { LabHttp.parseApiUri("http://user:pass@192.168.1.1/") }
        assertThrowsIo { LabHttp.parseApiUri("javascript:alert(1)") }
    }

    @Test
    fun labHttpStripsSensitiveHeadersAcrossOrigins() {
        val a = URI("http://192.168.10.2:9000/api/endpoints")
        val same = URI("http://192.168.10.2:9000/api/other")
        val otherPort = URI("http://192.168.10.2:9443/api/other")
        val otherHost = URI("http://192.168.10.3:9000/api/other")
        assertFalse(LabHttp.shouldStripAuthOnRedirect(a, same))
        assertTrue(LabHttp.shouldStripAuthOnRedirect(a, otherPort))
        assertTrue(LabHttp.shouldStripAuthOnRedirect(a, otherHost))
    }

    @Test
    fun portainerImageRefAndCriticalityClassification() {
        val plain = PortainerClient.parseImageReference("nginx")
        assertEquals("nginx", plain.repository)
        assertEquals("latest", plain.tag)

        val tagged = PortainerClient.parseImageReference("ghcr.io/adguardteam/adguardhome:v0.107.55")
        assertEquals("ghcr.io/adguardteam/adguardhome", tagged.repository)
        assertEquals("v0.107.55", tagged.tag)

        val registryPort = PortainerClient.parseImageReference("registry.lan:5000/home/app")
        assertEquals("registry.lan:5000/home/app", registryPort.repository)
        assertEquals("latest", registryPort.tag)

        assertThrowsIo { PortainerClient.parseImageReference("pihole/pihole@sha256:1234") }
        assertThrowsIo { PortainerClient.parseImageReference("sha256:abcdef") }

        assertEquals(CriticalityKind.PORTAINER, PortainerClient.classifyCriticalContainer("portainer", "portainer/portainer-ce:latest"))
        assertTrue(PortainerClient.classifyCriticalContainer("portainer", "x").blocksSelfUpdate)
        assertEquals(CriticalityKind.DNS, PortainerClient.classifyCriticalContainer("pihole", "pihole/pihole:latest"))
        assertEquals(CriticalityKind.DNS, PortainerClient.classifyCriticalContainer("family-dns", "adguard/adguardhome:latest"))
        assertEquals(CriticalityKind.DNS, PortainerClient.classifyCriticalContainer("dnscrypt-proxy", "klutchell/dnscrypt-proxy:latest"))
        assertEquals(CriticalityKind.DNS, PortainerClient.classifyCriticalContainer("resolver", "custom:1", "dns-home"))
        assertEquals(CriticalityKind.DNS, PortainerClient.classifyCriticalContainer("dns-main", "", "dns-main"))
        assertEquals(CriticalityKind.NONE, PortainerClient.classifyCriticalContainer("addons", "my/addons:1", "addons"))
        assertEquals(CriticalityKind.PROXY, PortainerClient.classifyCriticalContainer("caddy", "caddy:2"))
        assertEquals(CriticalityKind.VPN, PortainerClient.classifyCriticalContainer("tailscale", "tailscale/tailscale:latest"))
        assertEquals(CriticalityKind.NONE, PortainerClient.classifyCriticalContainer("jellyfin", "jellyfin/jellyfin:latest"))
    }

    @Test
    fun portainerRecreatePayloadPreservesNetworksAndSkipsHostMode() {
        val bridgeInspect = LabHttp.json.parseToJsonElement(
            """
            {
              "Config": {"Image": "pihole/pihole:latest", "Env": ["TZ=UTC"], "Tty": false, "Labels": null},
              "HostConfig": {"NetworkMode": "dns_net", "RestartPolicy": {"Name": "unless-stopped"}},
              "NetworkSettings": {
                "Networks": {
                  "dns_net": {
                    "IPAMConfig": {"IPv4Address": "172.20.0.10"},
                    "Aliases": ["pihole"],
                    "MacAddress": ""
                  }
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        val out = LabHttp.json.parseToJsonElement(PortainerClient.buildRecreatePayload(bridgeInspect)).jsonObject
        assertEquals("pihole/pihole:latest", out["Image"].toString().trim('"'))
        assertNotNull(out["NetworkingConfig"]?.jsonObject?.get("EndpointsConfig")?.jsonObject?.get("dns_net"))
        assertNull(out["Labels"])

        val hostInspect = LabHttp.json.parseToJsonElement(
            """
            {
              "Config": {"Image": "adguard/adguardhome:latest"},
              "HostConfig": {"NetworkMode": "host"},
              "NetworkSettings": {"Networks": {"host": {}}}
            }
            """.trimIndent(),
        ).jsonObject
        val hostOut = LabHttp.json.parseToJsonElement(PortainerClient.buildRecreatePayload(hostInspect)).jsonObject
        assertNull(hostOut["NetworkingConfig"])
    }

    @Test
    fun portainerPullStreamErrorAndLogDecoder() {
        val okPull = """{"status":"Pulling from library/nginx"}
{"status":"Status: Image is up to date"}"""
        assertNull(PortainerClient.extractPullStreamError(okPull))

        val errPull = """{"status":"Pulling"}
{"errorDetail":{"message":"manifest unknown"},"error":"manifest unknown"}"""
        assertEquals("manifest unknown", PortainerClient.extractPullStreamError(errPull))

        val line1 = "hello stdout\n".toByteArray(Charsets.UTF_8)
        val line2 = "warn stderr\n".toByteArray(Charsets.UTF_8)
        val mux = ByteBuffer.allocate(8 + line1.size + 8 + line2.size)
            .put(1).put(0).put(0).put(0).putInt(line1.size).put(line1)
            .put(2).put(0).put(0).put(0).putInt(line2.size).put(line2)
            .array()
        assertEquals("hello stdout\nwarn stderr\n", PortainerClient.decodeDockerLogs(mux))
        assertEquals("plain tty output", PortainerClient.decodeDockerLogs("plain tty output".toByteArray()))
        assertEquals("", PortainerClient.decodeDockerLogs(ByteArray(0)))
    }

    @Test
    fun piholeV6ParsesStringBlockingStateAndStats() {
        val stats = """{"queries":{"total":1200,"blocked":300,"percent_blocked":25.0},"clients":{"active":4},"gravity":{"domains_being_blocked":100000}}"""
        val enabledJson = """{"blocking":"enabled","timer":null}"""
        val disabledJson = """{"blocking":"disabled","timer":240.4}"""

        val s1 = PiholeV6Client.parseSummary(stats, enabledJson)
        assertTrue(s1.blockingEnabled)
        assertNull(s1.timerSeconds)
        assertEquals(1200L, s1.totalQueries)
        assertEquals(25.0, s1.percentBlocked, 0.001)

        val s2 = PiholeV6Client.parseSummary(stats, disabledJson)
        assertFalse(s2.blockingEnabled)
        assertEquals(240L, s2.timerSeconds)

        val err = PiholeV6Client.extractError("Pi-hole", 401, """{"error":{"key":"unauthorized","message":"Invalid session"}}""")
        assertTrue(err.contains("Invalid session"))
        assertThrowsIo { PiholeV6Client.parseBlockingState("""{"blocking":"mystery"}""") }
    }

    @Test
    fun adGuardHandlesZeroQueriesWithoutNaN() {
        val status = """{"version":"v0.107.55","protection_enabled":true,"protection_disabled_duration":0,"running":true}"""
        val zeroStats = """{"num_dns_queries":0,"num_blocked_filtering":0,"avg_processing_time":0.0}"""
        val s0 = AdGuardClient.parseSummary(status, zeroStats)
        assertEquals(0.0, s0.percentBlocked, 0.0001)
        assertFalse(s0.percentBlocked.isNaN())

        val stats = """{"num_dns_queries":1000,"num_blocked_filtering":200,"num_replaced_safebrowsing":10,"num_replaced_parental":40,"avg_processing_time":0.015}"""
        val s1 = AdGuardClient.parseSummary(status, stats)
        assertEquals(250L, s1.blockedQueries)
        assertEquals(25.0, s1.percentBlocked, 0.001)
        assertEquals(15.0, s1.avgProcessingMs, 0.001)
        assertEquals(1234, AdGuardClient.parseRefreshCount("""{"updated":1234}"""))
        assertNull(AdGuardClient.parseRefreshCount("OK"))
    }

    @Test
    fun openWrtUbusParsesLoginAndMixedLeaseFormats() {
        val loginOk = """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok123"}]}"""
        assertEquals("tok123", OpenWrtUbusClient.parseLoginSession(loginOk))

        val loginFail = """{"jsonrpc":"2.0","id":1,"result":[6]}"""
        assertThrowsIo { OpenWrtUbusClient.parseLoginSession(loginFail) }

        val leasesJson = """
            {
              "jsonrpc":"2.0",
              "id":1,
              "result":[0,{
                "dhcp_leases":[
                  {"expires":1700003600,"macaddr":"aa:bb:cc:dd:ee:02","ipaddr":"192.168.1.20","hostname":""},
                  {"expires":1800,"macaddr":"aa:bb:cc:dd:ee:01","ipaddr":"192.168.1.2","hostname":"armbian"},
                  {"expires":0,"macaddr":"aa:bb:cc:dd:ee:03","ipaddr":"192.168.1.3","hostname":"switch"}
                ]
              }]
            }
        """.trimIndent()
        val parsed = OpenWrtUbusClient.parseUbusCallResult(leasesJson)
        val leases = OpenWrtUbusClient.parseDhcpLeases(parsed.payload, nowEpochSec = 1700000000L)
        assertEquals(3, leases.size)
        assertEquals("armbian", leases[0].hostname)
        assertEquals(1800L, leases[0].expiresSeconds)
        assertEquals("switch", leases[1].hostname)
        assertNull(leases[1].expiresSeconds)
        assertEquals("(no hostname)", leases[2].hostname)
        assertEquals(3600L, leases[2].expiresSeconds)
        assertEquals("AA:BB:CC:DD:EE:02", leases[2].macAddress)
    }

    @Test
    fun lanScannerClassifiesSubnetsAndServiceFingerprints() {
        assertEquals("192.168.1", LanScanner.deriveIpv4Prefix("192.168.1.42"))
        assertEquals("192.168.100", LanScanner.normalizeSubnetPrefix("192.168.100.0/24"))
        assertEquals("10.0.1", LanScanner.normalizeSubnetPrefix("10.0.1."))
        assertNull(LanScanner.normalizeSubnetPrefix("8.8.8"))
        assertNull(LanScanner.normalizeSubnetPrefix("not-an-ip"))

        assertEquals("2.21.5", LanScanner.classifyPortainerStatus(200, """{"Version":"2.21.5","InstanceID":"abc"}"""))
        assertNull(LanScanner.classifyPortainerStatus(200, """{"Version":"1.0"}"""))

        assertTrue(LanScanner.classifyUbusResponse(200, """{"jsonrpc":"2.0","id":1,"result":[6]}"""))
        assertFalse(LanScanner.classifyUbusResponse(200, """{"ok":true}"""))

        assertEquals(
            "Pi-hole v6 (enabled)",
            LanScanner.classifyPiholeV6Response(200, """{"blocking":"enabled","took":0.001}"""),
        )
        assertEquals(
            "Pi-hole v6 (App Password required)",
            LanScanner.classifyPiholeV6Response(401, """{"error":{"key":"unauthorized"},"took":0.001}"""),
        )
        assertNull(LanScanner.classifyPiholeV6Response(401, "Unauthorized"))

        assertEquals(
            "AdGuard Home v0.107.55",
            LanScanner.classifyAdGuardResponse(200, """{"version":"v0.107.55","protection_enabled":true}""", ""),
        )
        assertEquals(
            "AdGuard Home (login required)",
            LanScanner.classifyAdGuardResponse(401, "", """Basic realm="AdGuard Home""""),
        )

        assertEquals(
            DiscoveryTarget.SWITCH,
            LanScanner.classifyWebUiFingerprint("<title>Ruijie Reyee eWeb</title>", "", "")?.first,
        )
        assertEquals(
            DiscoveryTarget.ONT,
            LanScanner.classifyWebUiFingerprint("<title>EchoLife HG8245H</title>", "", "")?.first,
        )
        assertEquals(
            DiscoveryTarget.ADGUARD,
            LanScanner.classifyWebUiFingerprint("<title>AdGuard Home</title>", "/login.html", "")?.first,
        )
        // Ensure generic words containing "ont" (like "content") do not false-match ONT Huawei.
        assertNull(LanScanner.classifyWebUiFingerprint("<html><body>content control panel</body></html>", "", ""))
    }

    @Test
    fun portainerEndpointParsesPascalCaseFields() {
        val raw = """[{"Id":3,"Name":"local","Type":1}]"""
        val list = LabHttp.json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(PortainerEndpointDto.serializer()),
            raw,
        )
        assertEquals(1, list.size)
        assertEquals(3, list[0].id)
        assertEquals("local", list[0].name)
    }

    @Test
    fun portainerStackUpdatePreservesEnvAndPullsSafely() {
        val raw = """{"Id":7,"Name":"dns-home","EndpointId":3,"Status":1,"Env":[{"name":"TZ","value":"UTC"},{"name":"API_KEY","value":"secret"}]}"""
        val dto = LabHttp.json.decodeFromString(PortainerStackDto.serializer(), raw)
        assertEquals(7, dto.id)
        assertEquals(3, dto.endpointId)
        assertEquals(1, dto.status)
        assertEquals("Active", PortainerClient.stackStatusLabel(dto.status))
        assertEquals("Inactive", PortainerClient.stackStatusLabel(2))
        assertEquals(2, dto.env.size)

        val payload = PortainerClient.buildStackUpdatePayload(
            stackFileContent = "services:\n  app:\n    image: alpine:latest\n",
            env = listOf(StackEnvDto("TZ", "UTC"), StackEnvDto("PUID", "1000")),
        )
        val obj = LabHttp.json.parseToJsonElement(payload).jsonObject
        assertEquals("true", obj["pullImage"].toString())
        assertEquals("false", obj["prune"].toString())
        assertTrue(obj["env"].toString().contains("UTC"))
        assertTrue(obj["env"].toString().contains("PUID"))

        val activeItem = com.dev.hearth.data.model.DockerStackItem(1, "dns", 3, 1, "Active", 0, CriticalityKind.DNS)
        val deployingItem = activeItem.copy(id = 2, name = "monitoring", statusCode = 3, statusLabel = "Deploying")
        assertFalse(com.dev.hearth.ui.HearthViewModel.shouldPollDeployingStacks(listOf(activeItem)))
        assertTrue(com.dev.hearth.ui.HearthViewModel.shouldPollDeployingStacks(listOf(activeItem, deployingItem)))
    }

    @Test
    fun registryUpdateCheckerParsesTargetsChallengesAndDigests() {
        val hubLib = RegistryUpdateChecker.parseRegistryTarget("caddy:2")
        assertEquals("registry-1.docker.io", hubLib?.registryHost)
        assertEquals("library/caddy", hubLib?.repository)
        assertEquals("2", hubLib?.tag)

        val hubOrg = RegistryUpdateChecker.parseRegistryTarget("nicolargo/glances:latest")
        assertEquals("registry-1.docker.io", hubOrg?.registryHost)
        assertEquals("nicolargo/glances", hubOrg?.repository)

        val ghcr = RegistryUpdateChecker.parseRegistryTarget("ghcr.io/org/app:v1.2")
        assertEquals("ghcr.io", ghcr?.registryHost)
        assertEquals("org/app", ghcr?.repository)
        assertEquals("v1.2", ghcr?.tag)
        assertNull(RegistryUpdateChecker.parseRegistryTarget("nginx@sha256:${"a".repeat(64)}"))

        val challenge = RegistryUpdateChecker.parseBearerChallenge(
            """Bearer realm="https://auth.docker.io/token",service="registry.docker.io",scope="repository:library/caddy:pull"""",
        )
        assertEquals("https://auth.docker.io/token", challenge?.realm)
        assertEquals("registry.docker.io", challenge?.service)
        assertNull(RegistryUpdateChecker.parseBearerChallenge("""Bearer realm="http://insecure.example/token""""))

        val d1 = "sha256:${"1".repeat(64)}"
        val d2 = "sha256:${"2".repeat(64)}"
        assertEquals(
            ImageUpdateStatus.UP_TO_DATE,
            RegistryUpdateChecker.compareLocalAndRemote(listOf("library/caddy@$d1"), d1).status,
        )
        assertEquals(
            ImageUpdateStatus.UPDATE_AVAILABLE,
            RegistryUpdateChecker.compareLocalAndRemote(listOf("library/caddy@$d1"), d2).status,
        )
        assertEquals(
            ImageUpdateStatus.UNKNOWN,
            RegistryUpdateChecker.compareLocalAndRemote(listOf("invalid"), d2).status,
        )
    }

    @Test
    fun glancesParserAndSshUriBuilderHandleEdgeCases() {
        val summary = GlancesClient.parseSummary(
            apiVersion = 4,
            quicklookJson = """{"cpu":18.4,"mem":42.1}""",
            memJson = """{"used":2147483648,"total":4294967296,"percent":50.0}""",
            fsJson = """[{"mnt_point":"/boot","used":100,"size":500,"percent":20.0},{"mnt_point":"/","used":10737418240,"size":32212254720,"percent":33.3}]""",
            sensorsJson = """[{"label":"fan1","unit":"RPM","value":1200},{"label":"soc-thermal","unit":"C","value":49.5},{"label":"bad","unit":"C","value":999}]""",
        )
        assertEquals(4, summary.apiVersion)
        assertEquals(18.4, summary.cpuPercent, 0.01)
        assertEquals(50.0, summary.memPercent, 0.01)
        assertEquals("/", summary.diskMount)
        assertEquals(49.5, summary.tempCelsius ?: -1.0, 0.01)
        assertEquals("soc-thermal", summary.tempLabel)

        val noSensors = GlancesClient.parseSummary(4, """{"cpu":0,"mem":0}""", "", "[]", "[]")
        assertNull(noSensors.tempCelsius)

        // Real Glances v5 envelope shape from lab-host ({"data": [...]} + /etc/hostname bind mount).
        val v5 = GlancesClient.parseSummary(
            apiVersion = 5,
            quicklookJson = """{"cpu":23.2,"mem":54.6,"cpu_log_core":4}""",
            memJson = """{"used":1073741824,"total":2040109465,"percent":54.6}""",
            fsJson = """{"data":[{"mnt_point":"/etc/hostname","device_name":"/dev/mmcblk0p2","fs_type":"ext4","size":30520246272,"used":23779246080,"free":6395146240,"percent":78.8}]}""",
            sensorsJson = """{"data":[{"label":"aml_thermal","unit":"C","value":53,"warning":null,"critical":null,"type":"temperature_core"}],"_key":"label"}""",
        )
        assertEquals(4, v5.cpuCores)
        assertEquals("(mmcblk0p2)", v5.diskMount)
        assertEquals(78.8, v5.diskPercent, 0.01)
        assertEquals(53.0, v5.tempCelsius ?: -1.0, 0.01)
        assertEquals("aml_thermal", v5.tempLabel)
        assertEquals("Glances API v4", LanScanner.classifyGlancesResponse(200, """{"cpu":1.0,"mem":2.0}""", 4))
        assertEquals("Glances API v5", LanScanner.classifyGlancesResponse(200, """{"cpu":1.0,"mem":2.0}""", 5))
        assertNull(LanScanner.classifyGlancesResponse(200, """{"hello":"world"}""", 4))

        val df = PortainerClient.parseSystemDf(
            """{"Images":[{"Size":500000000,"SharedSize":0,"Containers":1},{"Size":300000000,"SharedSize":50000000,"Containers":0}]}""",
        )
        assertEquals(2, df.totalImages)
        assertEquals(1, df.unusedImages)
        assertEquals(250000000L, df.reclaimableBytes)

        assertEquals("http://192.168.1.10:8082", HearthFormat.buildContainerWebUrl("http://192.168.1.10:9000", 8082))
        assertEquals("https://192.168.1.10:8443", HearthFormat.buildContainerWebUrl("http://192.168.1.10:9000", 8443))

        assertEquals("ssh://root@192.168.1.10", HearthFormat.buildSshUri("root@192.168.1.10", ""))
        assertEquals("ssh://nazz@192.168.1.10:2222", HearthFormat.buildSshUri("ssh://nazz@192.168.1.10:2222", ""))
        assertEquals("ssh://192.168.1.10", HearthFormat.buildSshUri("", "http://192.168.1.10:9000"))
        assertThrowsIo { HearthFormat.buildSshUri("", "") }
    }

    @Test
    fun labHttpStripsHeadersOnCrossOriginRedirectAndDowngradesPostToGet() {
        val seen = mutableListOf<Triple<URI, String, Map<String, String>>>()
        val factory: (URI) -> java.net.HttpURLConnection = { uri ->
            val headers = mutableMapOf<String, String>()
            val isFirst = uri.host == "192.168.1.10"
            FakeHttpUrlConnection(
                uri = uri,
                headersCaptured = headers,
                code = if (isFirst) 302 else 200,
                body = if (isFirst) "" else "ok",
                responseHeaders = if (isFirst) mapOf("Location" to listOf("https://cdn.example.com/result")) else emptyMap(),
                onConnect = { method -> seen += Triple(uri, method, headers.toMap()) },
            )
        }
        LabHttp.execute(
            url = "http://192.168.1.10:9000/start",
            method = "POST",
            headers = mapOf(
                "X-API-Key" to "ptr_secret",
                "X-FTL-SID" to "sid_secret",
                "Authorization" to "Bearer secret",
            ),
            jsonBody = "{}",
            connectionFactory = factory,
        ).use { resp ->
            assertEquals(200, resp.code)
            assertEquals("ok", resp.readBoundedString(1024, "test"))
        }
        assertEquals(2, seen.size)
        assertEquals("POST", seen[0].second)
        assertEquals(
            "application/json",
            seen[0].third.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value,
        )
        assertEquals("GET", seen[1].second)
        assertFalse(seen[1].third.keys.any { it.equals("X-API-Key", true) })
        assertFalse(seen[1].third.keys.any { it.equals("X-FTL-SID", true) })
        assertFalse(seen[1].third.keys.any { it.equals("Authorization", true) })
        assertFalse(seen[1].third.keys.any { it.equals("Content-Type", true) })
    }

    @Test
    fun piholeV6RetriesOn401AndTailsHugeGravityOutput() {
        var authCalls = 0
        var blockingCalls = 0
        val bigGravity = "x".repeat(700_000) + "DONE_OK"
        val factory: (URI) -> java.net.HttpURLConnection = { uri ->
            val path = uri.path
            when {
                path == "/api/auth" -> {
                    authCalls += 1
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"session":{"valid":true,"sid":"sid_$authCalls"}}""")
                }
                path == "/api/dns/blocking" -> {
                    blockingCalls += 1
                    if (blockingCalls == 1) {
                        FakeHttpUrlConnection(uri, mutableMapOf(), 401, """{"error":{"key":"unauthorized","message":"Expired"}}""")
                    } else {
                        FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"blocking":"enabled","timer":null}""")
                    }
                }
                path == "/api/action/gravity" -> {
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, bigGravity)
                }
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "")
            }
        }
        val client = PiholeV6Client(connectionFactory = factory)
        val result = kotlinx.coroutines.runBlocking {
            val state = client.setBlocking("http://192.168.1.10:8080", "pw", true)
            val tail = client.updateGravity("http://192.168.1.10:8080", "pw")
            state to tail
        }
        assertTrue(result.first.first)
        assertEquals(2, authCalls)
        assertEquals(2, blockingCalls)
        assertTrue(result.second.endsWith("DONE_OK"))
    }

    @Test
    fun portainerRecreateRollsBackWhenCreateFails() {
        val calls = mutableListOf<String>()
        val factory: (URI) -> java.net.HttpURLConnection = { uri ->
            val path = uri.path
            val query = uri.query.orEmpty()
            when {
                path.endsWith("/containers/old1/json") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"Name":"/app","State":{"Running":true},"Config":{"Image":"alpine:latest"},"HostConfig":{"NetworkMode":"bridge"}}""") { m -> calls += "$m $path" }
                path.endsWith("/images/create") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"status":"Downloaded"}""") { m -> calls += "$m $path" }
                path.endsWith("/containers/old1/rename") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "") { m -> calls += "$m $path?$query" }
                path.endsWith("/containers/old1/stop") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "") { m -> calls += "$m $path" }
                path.endsWith("/containers/create") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 500, """{"message":"boom"}""") { m -> calls += "$m $path" }
                path.endsWith("/containers/old1/start") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "") { m -> calls += "$m $path" }
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "") { m -> calls += "$m $path" }
            }
        }
        val client = PortainerClient(connectionFactory = factory)
        val item = com.dev.hearth.data.model.DockerContainerItem("old1", "app", "alpine:latest", "running", "Up", "", CriticalityKind.NONE)
        var msg = ""
        try {
            kotlinx.coroutines.runBlocking {
                client.recreateWithPull("http://192.168.1.10:9000", "ptr_k", 3, item) {}
            }
        } catch (e: IOException) {
            msg = e.message.orEmpty()
        }
        assertTrue(msg.contains("Old container restored."))
        assertTrue(calls.any { it.contains("rename?name=app") })
        assertTrue(calls.any { it.endsWith("/containers/old1/start") })
    }

    @Test
    fun dnsCacheAndStatsEndpointsSendExpectedPostHeaders() {
        val adCalls = mutableListOf<Triple<String, String, String?>>()
        val adClient = AdGuardClient(
            connectionFactory = { uri ->
                val headers = mutableMapOf<String, String>()
                FakeHttpUrlConnection(uri, headers, 200, "OK") { method ->
                    val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
                    adCalls += Triple(method, uri.path, ct)
                }
            },
        )
        val piCalls = mutableListOf<Triple<String, String, String?>>()
        val piClient = PiholeV6Client(
            connectionFactory = { uri ->
                val headers = mutableMapOf<String, String>()
                val body = if (uri.path == "/api/auth") """{"session":{"valid":true,"sid":"sid_1"}}""" else """{"status":"ok"}"""
                FakeHttpUrlConnection(uri, headers, 200, body) { method ->
                    val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
                    piCalls += Triple(method, uri.path, ct)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            adClient.resetStats("http://192.168.1.10:8085", "u", "p")
            adClient.clearCache("http://192.168.1.10:8085", "u", "p")
            piClient.restartDns("http://192.168.1.10:8080", "pw")
        }
        assertEquals(
            listOf(
                Triple("POST", "/control/stats_reset", "application/json"),
                Triple("POST", "/control/cache_clear", "application/json"),
            ),
            adCalls,
        )
        assertTrue(piCalls.contains(Triple("POST", "/api/action/restartdns", "application/json")))
    }

    @Test
    fun sshTargetKeyParsingFingerprintAndAnsiBufferWork() {
        val t1 = com.dev.hearth.data.network.ArmbianSshClient.parseTarget("nazz@192.168.1.10:2222", "")
        assertEquals("nazz", t1.user)
        assertEquals("192.168.1.10", t1.host)
        assertEquals(2222, t1.port)
        assertEquals("nazz@192.168.1.10:2222", t1.display)

        val t2 = com.dev.hearth.data.network.ArmbianSshClient.parseTarget("", "http://192.168.1.10:61208")
        assertEquals("root", t2.user)
        assertEquals("192.168.1.10", t2.host)
        assertEquals(22, t2.port)
        assertThrowsIo { com.dev.hearth.data.network.ArmbianSshClient.parseTarget("root@192.168.1.10:99999", "") }

        assertTrue(
            com.dev.hearth.data.network.ArmbianSshClient.looksLikePrivateKey(
                "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----",
            ),
        )
        assertFalse(
            com.dev.hearth.data.network.ArmbianSshClient.looksLikePrivateKey("ssh-ed25519 AAAAC3Nza user@host"),
        )

        val keyTypeBytes = "ssh-ed25519".toByteArray(Charsets.US_ASCII)
        val blob = ByteBuffer.allocate(4 + keyTypeBytes.size + 4)
            .putInt(keyTypeBytes.size).put(keyTypeBytes).putInt(0x01020304).array()
        assertEquals("ssh-ed25519", com.dev.hearth.data.network.ArmbianSshClient.readSshKeyType(blob))
        assertTrue(com.dev.hearth.data.network.ArmbianSshClient.computeSha256Fingerprint(blob).startsWith("SHA256:"))

        // Verify JSch + BouncyCastle can instantiate Ed25519 signature class on classpath.
        val sigClass = Class.forName("com.jcraft.jsch.bc.SignatureEd25519")
        assertNotNull(sigClass.getDeclaredConstructor().newInstance())

        val term = com.dev.hearth.data.network.TerminalTextBuffer(maxLines = 4)
        // PTY lines end with \r\n; \r must rewind cursor without erasing completed lines.
        term.append("\u001b[32mGet:1 armbian\u001b[0m\r\n")
        term.append("progress 10%\r83% ok\u001b[K\r\n")
        term.append("abx\bc\r\n")
        term.append("line4\u001b[2Kdone")
        assertEquals("Get:1 armbian\n83% ok\nabc\ndone", term.snapshot())
        assertEquals("83% ok", term.snapshot().lines()[1])

        // Verify ANSI SGR colors/styles survive into styledOutput while private CSI sequences do not leak styles.
        val ansi = com.dev.hearth.data.network.TerminalTextBuffer(maxLines = 10)
        ansi.append("\u001b[1;32mArmbian\u001b[0m \u001b[38;5;208mwarn\u001b[0m \u001b[38;2;10;20;30mrgb\u001b[0m\r\n")
        ansi.append("\u001b[>4;2mplain\r\u001b[31merr\u001b[0m")
        assertEquals("Armbian warn rgb\nerrin", ansi.snapshot())
        val runs = ansi.snapshotStyled()
        assertEquals("Armbian", runs[0].text)
        assertEquals(2, runs[0].style.fg)
        assertTrue(runs[0].style.bold)
        assertEquals("warn", runs.first { it.text == "warn" }.text)
        assertEquals(208, runs.first { it.text == "warn" }.style.fg)
        val rgbRun = runs.first { it.text == "rgb" }
        assertEquals(
            com.dev.hearth.data.model.TerminalStyle.RGB_FLAG or (10 shl 16) or (20 shl 8) or 30,
            rgbRun.style.fg,
        )
        assertEquals(
            com.dev.hearth.data.model.TerminalStyle.DEFAULT,
            runs.first { it.text == "in" }.style,
        )
        assertEquals(1, runs.first { it.text == "err" }.style.fg)
        ansi.clear()
        assertTrue(ansi.snapshotStyled().isEmpty())

        // Cursor-jump status redraw must keep prior lines instead of overwriting history.
        val apt = com.dev.hearth.data.network.TerminalTextBuffer(maxLines = 10)
        apt.append("Get:1 trixie\r\nGet:2 bookworm\r\n\u001b7\u001b[32;1f83% [7 linux-image]\u001b8")
        assertTrue(apt.snapshot().contains("Get:1 trixie"))
        assertTrue(apt.snapshot().contains("Get:2 bookworm"))
        assertTrue(apt.snapshot().contains("83% [7 linux-image]"))

        // SshSessionHub keeps process-wide state transitions coherent across disconnects and trust prompts.
        com.dev.hearth.data.network.SshSessionHub.markTrustDismissed("host key berubah")
        assertFalse(com.dev.hearth.data.network.SshSessionHub.state.value.awaitingTrust)
        assertEquals("host key berubah", com.dev.hearth.data.network.SshSessionHub.state.value.error)
        com.dev.hearth.data.network.SshSessionHub.disconnect(stopService = false)
        assertFalse(com.dev.hearth.data.network.SshSessionHub.state.value.connected)
        assertFalse(com.dev.hearth.data.network.SshSessionHub.state.value.connecting)
    }

    @Test
    fun auditRegressionTestsCoverAdGuardGlancesStacksLargePullAndSshTofu() {
        // 1) AdGuard 401 surfaces clear login message.
        val adg401 = AdGuardClient { uri -> FakeHttpUrlConnection(uri, mutableMapOf(), 401, "") }
        var adgErr = ""
        try {
            kotlinx.coroutines.runBlocking { adg401.fetchSummary("http://192.168.1.10:8085", "u", "bad") }
        } catch (e: IOException) {
            adgErr = e.message.orEmpty()
        }
        assertTrue(adgErr.contains("401"))

        // 2) Glances falls back from HTTP 404 on v5 to v4 cleanly.
        val glancesClient = GlancesClient { uri ->
            when (uri.path) {
                "/api/5/quicklook" -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, """{"detail":"Not Found"}""")
                "/api/4/quicklook" -> FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"cpu":12.5,"mem":40.0}""")
                "/api/4/mem" -> FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"used":1000,"total":2500,"percent":40.0}""")
                "/api/4/fs" -> FakeHttpUrlConnection(uri, mutableMapOf(), 200, """[{"mnt_point":"/","used":500,"size":1000,"percent":50.0}]""")
                "/api/4/sensors" -> FakeHttpUrlConnection(uri, mutableMapOf(), 200, "[]")
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "")
            }
        }
        val gs = kotlinx.coroutines.runBlocking { glancesClient.fetchSummary("http://192.168.1.10:61208") }
        assertEquals(4, gs.apiVersion)
        assertEquals(12.5, gs.cpuPercent, 0.01)

        // 3) Portainer updateStackWithPull preserves env array and rejects empty Compose content.
        var stackPutBody = ""
        val putStream = java.io.ByteArrayOutputStream()
        val portainerOk = PortainerClient { uri ->
            when {
                uri.path == "/api/stacks/7" && uri.query.orEmpty().contains("endpointId=3") ->
                    object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                        override fun getOutputStream(): java.io.OutputStream = putStream
                        override fun getResponseCode(): Int {
                            stackPutBody = putStream.toString(Charsets.UTF_8.name())
                            return 200
                        }
                    }
                uri.path == "/api/stacks/7" ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"Id":7,"Name":"dns","EndpointId":3,"Status":1,"Env":[{"name":"TZ","value":"UTC"}]}""")
                uri.path == "/api/stacks/7/file" ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"StackFileContent":"services:\n  pihole:\n    image: pihole/pihole:latest\n"}""")
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "{}")
            }
        }
        val stackItem = com.dev.hearth.data.model.DockerStackItem(7, "dns", 3, 1, "Active", 1, CriticalityKind.DNS)
        val stackMsg = kotlinx.coroutines.runBlocking {
            portainerOk.updateStackWithPull("http://192.168.1.10:9000", "ptr_k", 3, stackItem) {}
        }
        assertTrue(stackMsg.contains("pullImage=true"))
        assertTrue(stackPutBody.contains("UTC"))
        assertTrue(stackPutBody.contains(""""pullImage":true"""))

        var blankPutCalled = false
        val portainerBlank = PortainerClient { uri ->
            when {
                uri.path == "/api/stacks/7" && uri.query.orEmpty().contains("endpointId=3") -> {
                    blankPutCalled = true
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}")
                }
                uri.path == "/api/stacks/7" ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"Id":7,"Name":"dns","EndpointId":3,"Status":1,"Env":[]}""")
                uri.path == "/api/stacks/7/file" ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"StackFileContent":"   "}""")
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "{}")
            }
        }
        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                portainerBlank.updateStackWithPull("http://192.168.1.10:9000", "ptr_k", 3, stackItem) {}
            }
        }
        assertFalse(blankPutCalled)

        // 4) Streaming Docker pull >4 MB succeeds without tripping the old 4 MB body limit.
        val pullLine = """{"status":"Downloading","progressDetail":{"current":100,"total":200}}""" + "\n"
        val bigPull = pullLine.repeat(65_000) + """{"status":"Status: Image is up to date"}""" + "\n"
        assertTrue(bigPull.toByteArray(Charsets.UTF_8).size > 4 * 1024 * 1024)
        val pullClient = PortainerClient { uri ->
            val path = uri.path
            when {
                path.endsWith("/containers/old2/json") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"Name":"/big","State":{"Running":true},"Config":{"Image":"alpine:latest"},"HostConfig":{"NetworkMode":"bridge"}}""")
                path.endsWith("/images/create") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, bigPull)
                path.endsWith("/containers/old2/rename") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "")
                path.endsWith("/containers/old2/stop") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "")
                path.endsWith("/containers/create") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 201, """{"Id":"new2"}""")
                path.endsWith("/containers/new2/start") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "")
                path.endsWith("/containers/old2") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 204, "")
                else -> FakeHttpUrlConnection(uri, mutableMapOf(), 404, "")
            }
        }
        val bigContainer = com.dev.hearth.data.model.DockerContainerItem("old2", "big", "alpine:latest", "running", "Up", "", CriticalityKind.NONE)
        val pullRes = kotlinx.coroutines.runBlocking {
            pullClient.recreateWithPull("http://192.168.1.10:9000", "ptr_k", 3, bigContainer) {}
        }
        assertTrue(pullRes.contains("Updated"))

        // 5) SSH TOFU verification distinguishes Unknown, Match, and Mismatch.
        val keyType = "ssh-ed25519".toByteArray(Charsets.US_ASCII)
        val blob1 = ByteBuffer.allocate(4 + keyType.size + 4).putInt(keyType.size).put(keyType).putInt(111).array()
        val blob2 = ByteBuffer.allocate(4 + keyType.size + 4).putInt(keyType.size).put(keyType).putInt(222).array()
        val unknown = com.dev.hearth.data.network.ArmbianSshClient.verifyHostKey("192.168.1.10:22", null, blob1)
        assertTrue(unknown?.check is com.dev.hearth.data.network.SshHostKeyCheck.Unknown)
        val pinned = (unknown?.check as com.dev.hearth.data.network.SshHostKeyCheck.Unknown).serverKey
        assertNull(com.dev.hearth.data.network.ArmbianSshClient.verifyHostKey("192.168.1.10:22", pinned, blob1))
        val mismatch = com.dev.hearth.data.network.ArmbianSshClient.verifyHostKey("192.168.1.10:22", pinned, blob2)
        assertTrue(mismatch?.check is com.dev.hearth.data.network.SshHostKeyCheck.Mismatch)

        // 6) SSH command history skips trivial entries, deduplicates, and caps at 30.
        assertNull(com.dev.hearth.ui.HearthViewModel.filterAndPrependSshHistory(emptyList(), "y"))
        assertNull(com.dev.hearth.ui.HearthViewModel.filterAndPrependSshHistory(emptyList(), "clear"))
        assertNull(com.dev.hearth.ui.HearthViewModel.filterAndPrependSshHistory(emptyList(), "exit"))
        val existing = (1..30).map { "cmd-$it" }
        val updated = com.dev.hearth.ui.HearthViewModel.filterAndPrependSshHistory(existing, "  cmd-5  ")!!
        assertEquals(30, updated.size)
        assertEquals("cmd-5", updated.first())
        assertEquals(1, updated.count { it == "cmd-5" })
    }

    @Test
    fun openWrtBoardInterfacesSqmAndRollbackApplyWork() {
        val boardJson = LabHttp.json.parseToJsonElement(
            """{"kernel":"6.18.71-ophub","hostname":"OpenWrt","model":"Router-X","release":{"description":"OpenWrt SNAPSHOT r0-0000000"}}""",
        ).jsonObject
        val infoJson = LabHttp.json.parseToJsonElement(
            """{"uptime":20040,"load":[0,0,0],"memory":{"total":822083584,"available":632000000}}""",
        ).jsonObject
        val board = OpenWrtUbusClient.parseBoardInfo(boardJson, infoJson)
        assertEquals("Router-X", board.model)
        assertEquals(20040L, board.uptimeSeconds)
        assertTrue((board.memUsedPercent ?: 0.0) in 20.0..25.0)

        val dumpJson = LabHttp.json.parseToJsonElement(
            """{"interface":[
                {"interface":"loopback","up":true,"proto":"static","device":"lo"},
                {"interface":"family","up":true,"proto":"static","device":"br-lan.4","ipv4-address":[{"address":"192.168.20.1","mask":24}]},
                {"interface":"wan","up":true,"proto":"pppoe","device":"br-lan.2","l3_device":"pppoe-wan","ipv4-address":[{"address":"198.51.100.10","mask":32}]},
                {"interface":"tailscale","up":true,"proto":"none","device":"tailscale0"}
            ]}""",
        ).jsonObject
        val ifaces = OpenWrtUbusClient.parseInterfaces(dumpJson)
        assertEquals(3, ifaces.size)
        assertEquals("wan", ifaces[0].name)
        assertEquals("pppoe-wan", ifaces[0].device)
        assertEquals("198.51.100.10/32", ifaces[0].ipv4Addresses.first())

        val sqmJson = LabHttp.json.parseToJsonElement(
            """{"values":{
                "eth1":{".type":"queue",".name":"eth1","enabled":"1","interface":"pppoe-wan","download":"170000","upload":"60000","qdisc":"cake","script":"piece_of_cake.qos"},
                "cfg02c8f4":{".type":"queue",".name":"cfg02c8f4","enabled":"1","interface":"br-lan.4","download":"5000","upload":"30000","qdisc":"cake","script":"piece_of_cake.qos"}
            }}""",
        ).jsonObject
        val queues = OpenWrtUbusClient.parseSqmQueues(sqmJson)
        assertEquals(2, queues.size)
        assertEquals("eth1", queues[0].sectionName)
        assertEquals(170000, queues[0].downloadKbps)
        assertEquals("cfg02c8f4", queues[1].sectionName)

        val rpcCalls = mutableListOf<String>()
        val client = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}""") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    rpcCalls += sent
                    val reply = if (sent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val msg = kotlinx.coroutines.runBlocking {
            client.updateSqmQueue("http://192.168.1.1/ubus", "root", "pw", "cfg02c8f4", true, 8000, 25000)
        }
        assertTrue(msg.contains("confirmed"))
        assertTrue(rpcCalls.any { it.contains(""""uci","set"""") && it.contains("cfg02c8f4") && it.contains("8000") })
        assertTrue(rpcCalls.any { it.contains(""""uci","apply"""") && it.contains(""""rollback":true""") && it.contains(""""timeout":30""") })
        assertTrue(rpcCalls.any { it.contains(""""system","board"""") })
        assertTrue(rpcCalls.any { it.contains(""""uci","confirm"""") })

        val fwJson = LabHttp.json.parseToJsonElement(
            """{"values":{
                "cfg01dc81":{".type":"zone",".name":"cfg01dc81","name":"wan","input":"REJECT","output":"ACCEPT","forward":"REJECT","masq":"1"},
                "cfg02rule":{".type":"rule",".name":"cfg02rule","name":"Allow-Ping","src":"wan","proto":["icmp"],"target":"ACCEPT"},
                "cfg03off":{".type":"rule",".name":"cfg03off","name":"Block-Guest","src":"guest","dest":"lan","enabled":"0","target":"REJECT"},
                "cfg04fwd":{".type":"redirect",".name":"cfg04fwd","name":"Web-LAN","src":"wan","src_dport":"8080","dest":"lan","dest_ip":"192.168.1.10","dest_port":"80","proto":["tcp","udp"]}
            }}""",
        ).jsonObject
        val fw = OpenWrtUbusClient.parseFirewall(fwJson)
        assertEquals(1, fw.zones.size)
        assertTrue(fw.zones[0].masq)
        assertEquals(2, fw.rules.size)
        assertTrue(fw.rules[0].enabled)
        assertFalse(fw.rules[1].enabled)
        assertEquals(1, fw.redirects.size)
        assertEquals("tcp/udp", fw.redirects[0].proto)

        val fwCalls = mutableListOf<String>()
        val fwClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    fwCalls += sent
                    val reply = if (sent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val fwMsg = kotlinx.coroutines.runBlocking {
            fwClient.setFirewallEnabled("http://192.168.1.1/ubus", "root", "pw", "cfg03off", "Block-Guest", true)
        }
        assertTrue(fwMsg.contains("enabled"))
        assertTrue(fwCalls.any { it.contains(""""uci","set"""") && it.contains("cfg03off") && it.contains(""""enabled":"1"""") })
        assertTrue(fwCalls.any { it.contains(""""uci","apply"""") && it.contains(""""rollback":true""") })
        assertTrue(fwCalls.any { it.contains(""""uci","confirm"""") })
    }

    @Test
    fun openWrtRevertNoDataIpv6InterfacesAndHelpersWork() {
        val revertCalls = mutableListOf<String>()
        val revertClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    revertCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") -> """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                        sent.contains(""""uci","apply"""") -> """{"jsonrpc":"2.0","id":1,"result":[4]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        var revertMsg = ""
        try {
            kotlinx.coroutines.runBlocking {
                revertClient.updateSqmQueue("http://192.168.1.1/ubus", "root", "pw", "eth1", true, 150000, 50000)
            }
        } catch (e: IOException) {
            revertMsg = e.message.orEmpty()
        }
        assertTrue(revertMsg.contains("reverted"))
        assertTrue(revertCalls.any { it.contains(""""uci","revert"""") && it.contains(""""config":"sqm"""") })
        assertFalse(revertCalls.any { it.contains(""""uci","confirm"""") })

        val noDataCalls = mutableListOf<String>()
        val noDataClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    noDataCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") -> """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                        sent.contains(""""uci","apply"""") -> """{"jsonrpc":"2.0","id":1,"result":[5]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val noDataMsg = kotlinx.coroutines.runBlocking {
            noDataClient.setFirewallEnabled("http://192.168.1.1/ubus", "root", "pw", "cfg03off", "Block-Guest", false)
        }
        assertEquals("No firewall changes to apply.", noDataMsg)
        assertFalse(noDataCalls.any { it.contains(""""uci","confirm"""") })
        assertFalse(noDataCalls.any { it.contains(""""uci","revert"""") })

        val ipv6Dump = LabHttp.json.parseToJsonElement(
            """{"interface":[
                {"interface":"wan_6","up":true,"proto":"dhcpv6","device":"pppoe-wan","ipv6-address":[{"address":"2001:db8:1234::1","mask":64}],"ipv6-prefix":[{"address":"2001:db8:1234::","mask":64}]}
            ]}""",
        ).jsonObject
        val ipv6Ifaces = OpenWrtUbusClient.parseInterfaces(ipv6Dump)
        assertEquals(1, ipv6Ifaces.size)
        assertEquals(listOf("2001:db8:1234::1/64", "2001:db8:1234::/64"), ipv6Ifaces[0].ipv6Addresses)

        val ifaceCalls = mutableListOf<String>()
        val ifaceClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    ifaceCalls += sent
                    val reply = if (sent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val restartMsg = kotlinx.coroutines.runBlocking {
            ifaceClient.restartInterface("http://192.168.1.1/ubus", "root", "pw", "wan")
        }
        assertEquals("Interface wan restarted.", restartMsg)
        assertTrue(ifaceCalls.any { it.contains(""""network.interface.wan","restart"""") })
        assertFalse(ifaceCalls.any { it.contains(""""network.interface.wan","down"""") })

        val fallbackCalls = mutableListOf<String>()
        val fallbackClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    fallbackCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") ->
                            """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                        sent.contains(""""network.interface.wan","restart"""") ->
                            """{"jsonrpc":"2.0","id":1,"result":[2]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        assertEquals(
            "Interface wan restarted.",
            kotlinx.coroutines.runBlocking {
                fallbackClient.restartInterface("http://192.168.1.1/ubus", "root", "pw", "wan")
            },
        )
        val downIdx = fallbackCalls.indexOfFirst { it.contains(""""network.interface.wan","down"""") }
        val upIdx = fallbackCalls.indexOfFirst { it.contains(""""network.interface.wan","up"""") }
        assertTrue(downIdx >= 0 && upIdx > downIdx)
        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                ifaceClient.setInterfaceUp("http://192.168.1.1/ubus", "root", "pw", "wan;rm", true)
            }
        }

        val cfg = com.dev.hearth.data.model.DeviceEndpointConfig(
            openWrtUbusUrl = "http://192.168.1.1/ubus",
            openWrtUsername = "admin",
        )
        val sec = com.dev.hearth.data.model.HearthSecrets(openWrtPassword = "secret")
        val (target, creds) = com.dev.hearth.data.network.ArmbianSshClient.resolveEndpoint(
            com.dev.hearth.data.model.SshProfile.OPENWRT,
            cfg,
            sec,
        )
        assertEquals("admin", target.user)
        assertEquals("192.168.1.1", target.host)
        assertEquals(22, target.port)
        assertEquals("secret", creds.password)

        assertEquals("-", HearthFormat.formatUptime(null))
        assertEquals("<1m", HearthFormat.formatUptime(0L))
        assertEquals("1h 1m", HearthFormat.formatUptime(3660L))
        assertEquals("1d 1h", HearthFormat.formatUptime(90000L))
    }

    @Test
    fun openWrtDhcpPoolParseValidateAndUpdateWithOptionPreservation() {
        val dhcpJson = LabHttp.json.parseToJsonElement(
            """{"values":{
                "lan":{".type":"dhcp",".name":"lan","interface":"lan","start":"100","limit":"150","leasetime":"12h","dhcp_option":["3,192.168.1.1","6,192.168.1.10"]},
                "family":{".type":"dhcp",".name":"family","interface":"family","start":"50","limit":"100","leasetime":"24h","dhcp_option":"6,192.168.20.10"},
                "wan":{".type":"dhcp",".name":"wan","interface":"wan","ignore":"1"}
            }}""",
        ).jsonObject
        val pools = OpenWrtUbusClient.parseDhcpPools(dhcpJson)
        assertEquals(3, pools.size)
        assertEquals("wan", pools[0].interfaceName)
        assertFalse(pools[0].enabled)
        assertEquals(listOf("192.168.1.10"), pools[1].customDns)
        assertEquals(listOf("3,192.168.1.1", "6,192.168.1.10"), pools[1].rawDhcpOptions)
        assertEquals(listOf("192.168.20.10"), pools[2].customDns)

        assertEquals(
            listOf("3,192.168.1.1", "6,192.168.1.20,1.1.1.1"),
            OpenWrtUbusClient.buildUpdatedDhcpOptions(pools[1].rawDhcpOptions, "192.168.1.20, 1.1.1.1"),
        )
        assertEquals(
            listOf("3,192.168.1.1"),
            OpenWrtUbusClient.buildUpdatedDhcpOptions(pools[1].rawDhcpOptions, ""),
        )
        assertEquals(emptyList<String>(), OpenWrtUbusClient.buildUpdatedDhcpOptions(pools[2].rawDhcpOptions, ""))
        assertThrowsIo { OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), "999.1.1.1") }

        val rpcCalls = mutableListOf<String>()
        val client = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    rpcCalls += sent
                    val reply = if (sent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val msg = kotlinx.coroutines.runBlocking {
            client.updateDhcpPool(
                rawUrl = "http://192.168.1.1/ubus",
                username = "root",
                password = "pw",
                pool = pools[2],
                enabled = true,
                start = 60,
                limit = 120,
                leaseTime = "6h",
                customDnsRaw = "",
            )
        }
        assertTrue(msg.contains("confirmed"))
        assertTrue(rpcCalls.any { it.contains(""""uci","set"""") && it.contains(""""ignore":"0"""") && it.contains(""""leasetime":"6h"""") })
        assertTrue(rpcCalls.any { it.contains(""""uci","delete"""") && it.contains(""""option":"dhcp_option"""") })
        assertTrue(rpcCalls.any { it.contains(""""uci","apply"""") && it.contains(""""rollback":true""") })
        assertTrue(rpcCalls.any { it.contains(""""uci","confirm"""") })

        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                client.updateDhcpPool("http://192.168.1.1/ubus", "root", "pw", pools[1], true, 100, 150, "forever", "")
            }
        }
    }

    @Test
    fun hearthMonitorDiffsAvoidSpamAcrossDhcpDockerAndNodes() {
        val leases = listOf(
            com.dev.hearth.data.model.DhcpLeaseItem("phone", "192.168.1.20", "aa:bb:cc:dd:ee:01", 3600),
            com.dev.hearth.data.model.DhcpLeaseItem("tv", "192.168.1.21", "AA:BB:CC:DD:EE:02", 3600),
        )
        // First run records baseline silently without alerting existing LAN devices.
        val (firstAlert, baseline) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDhcpDevices(
            leases = leases,
            knownMacs = emptySet(),
            initialized = false,
        )
        assertTrue(firstAlert.isEmpty())
        assertEquals(setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"), baseline)

        // Renewals / case differences stay silent; only genuinely new MACs trigger an alert.
        val (secondAlert, nextKnown) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDhcpDevices(
            leases = leases + com.dev.hearth.data.model.DhcpLeaseItem("guest", "192.168.1.50", "aa:bb:cc:dd:ee:03", 3600),
            knownMacs = baseline,
            initialized = true,
        )
        assertEquals(listOf("guest"), secondAlert.map { it.hostname })
        assertTrue("AA:BB:CC:DD:EE:03" in nextKnown)

        // Docker updates notify once per remote digest and clear once updated.
        val c1 = com.dev.hearth.data.model.DockerContainerItem("1", "caddy", "caddy:latest", "running", "Up", "", CriticalityKind.PROXY)
        val u1 = mapOf("1" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.UPDATE_AVAILABLE, remoteDigest = "sha256:aaa"))
        val (docFresh1, notified1) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDockerUpdates(listOf(c1), u1, emptyMap())
        assertEquals(listOf("caddy"), docFresh1.map { it.first.name })
        val (docFresh2, notified2) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDockerUpdates(listOf(c1), u1, notified1)
        assertTrue(docFresh2.isEmpty())
        assertEquals(mapOf("caddy" to "sha256:aaa"), notified2)
        val uErr = mapOf("1" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.ERROR, message = "HTTP 429"))
        val (docOnErr, notifiedKept) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDockerUpdates(listOf(c1), uErr, notified2)
        assertTrue(docOnErr.isEmpty())
        assertEquals(mapOf("caddy" to "sha256:aaa"), notifiedKept)
        val uUpToDate = mapOf("1" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.UP_TO_DATE, remoteDigest = "sha256:aaa"))
        val (_, notifiedCleared) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDockerUpdates(listOf(c1), uUpToDate, notifiedKept)
        assertTrue(notifiedCleared.isEmpty())

        assertTrue(com.dev.hearth.data.network.HearthMonitorWorker.shouldRunDockerCheck(0L, 1_000L))
        assertFalse(com.dev.hearth.data.network.HearthMonitorWorker.shouldRunDockerCheck(1_000L, 1_000L + 60_000L))
        assertTrue(
            com.dev.hearth.data.network.HearthMonitorWorker.shouldRunDockerCheck(
                1_000L,
                1_000L + com.dev.hearth.data.network.HearthMonitorWorker.DOCKER_CHECK_INTERVAL_MS,
            ),
        )

        // Node alerts notify once on transition and stay quiet when all configured nodes drop simultaneously.
        val openWrtDown = com.dev.hearth.data.model.DeviceReachability(com.dev.hearth.data.model.DeviceKind.OPENWRT, "http://192.168.1.1", true, false)
        val armbianUp = com.dev.hearth.data.model.DeviceReachability(com.dev.hearth.data.model.DeviceKind.ARMBIAN, "http://192.168.1.10", true, true)
        val (n1, off1) = com.dev.hearth.data.network.HearthMonitorWorker.diffOfflineTransitions(listOf(openWrtDown, armbianUp), emptySet())
        assertEquals(listOf(com.dev.hearth.data.model.DeviceKind.OPENWRT), n1.map { it.kind })
        val (n2, _) = com.dev.hearth.data.network.HearthMonitorWorker.diffOfflineTransitions(listOf(openWrtDown, armbianUp), off1)
        assertTrue(n2.isEmpty())
        val armbianDown = armbianUp.copy(online = false)
        val (nAllDown, offKept) = com.dev.hearth.data.network.HearthMonitorWorker.diffOfflineTransitions(listOf(openWrtDown, armbianDown), off1)
        assertTrue(nAllDown.isEmpty())
        assertEquals(off1, offKept)

        // Empty first-run lease list must stay empty so baseline does not seal before OpenWrt reports leases.
        val (emptyFirstAlert, emptyFirstKnown) = com.dev.hearth.data.network.HearthMonitorWorker.diffNewDhcpDevices(
            leases = emptyList(),
            knownMacs = emptySet(),
            initialized = false,
        )
        assertTrue(emptyFirstAlert.isEmpty())
        assertTrue(emptyFirstKnown.isEmpty())
    }

    @Test
    fun appLockWizardAndLargeDhcpPoolLogicWork() {
        assertFalse(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = false, backgroundedAtMs = 100L, nowMs = 500_000L, autoLockSeconds = 0))
        assertFalse(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = true, backgroundedAtMs = 0L, nowMs = 500_000L, autoLockSeconds = 0))
        assertTrue(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = true, backgroundedAtMs = 1_000L, nowMs = 1_001L, autoLockSeconds = 0))
        assertFalse(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = true, backgroundedAtMs = 1_000L, nowMs = 60_999L, autoLockSeconds = 60))
        assertTrue(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = true, backgroundedAtMs = 1_000L, nowMs = 61_000L, autoLockSeconds = 60))
        assertTrue(com.dev.hearth.ui.AppLockHelper.shouldRelock(enabled = true, backgroundedAtMs = 5_000L, nowMs = 4_000L, autoLockSeconds = 60))

        assertFalse(com.dev.hearth.data.model.DeviceEndpointConfig().hasAnyEndpoint())
        assertTrue(com.dev.hearth.data.model.DeviceEndpointConfig(piholeUrl = "http://192.168.1.10:8080").hasAnyEndpoint())

        val largePoolJson = LabHttp.json.parseToJsonElement(
            """{"values":{"lan":{".type":"dhcp",".name":"lan","interface":"lan","start":"10","limit":"500","leasetime":"12h"}}}""",
        ).jsonObject
        val largePools = OpenWrtUbusClient.parseDhcpPools(largePoolJson)
        assertEquals(1, largePools.size)
        assertEquals(500, largePools[0].limit)
    }

    @Test
    fun gitHubAccessGateChecksOwnerNumericIdAndRejectsBadTokens() {
        val seenHeaders = mutableMapOf<String, String>()
        val okLogin = kotlinx.coroutines.runBlocking {
            com.dev.hearth.data.network.GitHubAccessGate.verifyToken("ghp_test_token") { uri ->
                FakeHttpUrlConnection(
                    uri = uri,
                    headersCaptured = seenHeaders,
                    code = 200,
                    body = """{"id":48650357,"login":"tekocheng"}""",
                )
            }
        }
        assertEquals("tekocheng", okLogin)
        assertEquals("Bearer ghp_test_token", seenHeaders["Authorization"])
        assertEquals("application/vnd.github+json", seenHeaders["Accept"])

        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                com.dev.hearth.data.network.GitHubAccessGate.verifyToken("   ") { uri ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}")
                }
            }
        }
        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                com.dev.hearth.data.network.GitHubAccessGate.verifyToken("bad_tok") { uri ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 401, """{"message":"Bad credentials"}""")
                }
            }
        }
        var wrongOwnerMsg = ""
        try {
            kotlinx.coroutines.runBlocking {
                com.dev.hearth.data.network.GitHubAccessGate.verifyToken("other_tok") { uri ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"id":999,"login":"stranger"}""")
                }
            }
        } catch (e: IOException) {
            wrongOwnerMsg = e.message.orEmpty()
        }
        assertTrue(wrongOwnerMsg.contains("@stranger"))
    }

    @Test
    fun openWrtStaticDhcpLeasesParseValidateAddUpdateAndDelete() {
        val dhcpJson = LabHttp.json.parseToJsonElement(
            """{"values":{
                "lan":{".type":"dhcp",".name":"lan","interface":"lan","start":"100","limit":"150","leasetime":"12h"},
                "cfg01host":{".type":"host",".name":"cfg01host","name":"nas","mac":"aa:bb:cc:dd:ee:10","ip":"192.168.1.10","leasetime":"24h"},
                "cfg02host":{".type":"host",".name":"cfg02host","name":"switch","mac":["aa:bb:cc:dd:ee:02","aa:bb:cc:dd:ee:99"],"ip":"192.168.1.2"}
            }}""",
        ).jsonObject
        val hosts = OpenWrtUbusClient.parseStaticLeases(dhcpJson)
        assertEquals(2, hosts.size)
        assertEquals("switch", hosts[0].name)
        assertEquals("AA:BB:CC:DD:EE:02", hosts[0].mac)
        assertEquals(listOf("AA:BB:CC:DD:EE:99"), hosts[0].extraMacs)
        assertEquals("nas", hosts[1].name)
        assertEquals("24h", hosts[1].leaseTime)

        assertEquals("AA:BB:CC:DD:EE:01", OpenWrtUbusClient.normalizeAndValidateMac("aa-bb-cc-dd-ee-01"))
        assertThrowsIo { OpenWrtUbusClient.normalizeAndValidateMac("not-a-mac") }
        assertTrue(OpenWrtUbusClient.isValidIpv4("192.168.1.50"))
        assertFalse(OpenWrtUbusClient.isValidIpv4("192.168.1.999"))

        val rpcCalls = mutableListOf<String>()
        val client = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    rpcCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") -> """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                        sent.contains(""""uci","add"""") -> """{"jsonrpc":"2.0","id":1,"result":[0,{"section":"cfg03new"}]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val addMsg = kotlinx.coroutines.runBlocking {
            client.saveStaticLease("http://192.168.1.1/ubus", "root", "pw", null, "cam", "aa:bb:cc:dd:ee:30", "192.168.1.30", "12h")
        }
        assertTrue(addMsg.contains("confirmed"))
        assertTrue(rpcCalls.any { it.contains(""""uci","add"""") && it.contains(""""type":"host"""") && it.contains("192.168.1.30") })

        val editMsg = kotlinx.coroutines.runBlocking {
            client.saveStaticLease("http://192.168.1.1/ubus", "root", "pw", hosts[0].sectionName, "switch", hosts[0].mac, hosts[0].ip, "", hosts[0].extraMacs)
        }
        assertTrue(editMsg.contains("confirmed"))
        assertTrue(rpcCalls.any { it.contains(""""uci","set"""") && it.contains("""["AA:BB:CC:DD:EE:02","AA:BB:CC:DD:EE:99"]""") })

        val delMsg = kotlinx.coroutines.runBlocking {
            client.deleteStaticLease("http://192.168.1.1/ubus", "root", "pw", hosts[0])
        }
        assertTrue(delMsg.contains("removed"))
        assertTrue(rpcCalls.any { it.contains(""""uci","delete"""") && it.contains("cfg02host") })
    }

    @Test
    fun openWrtReloginsOnJsonRpcAccessDeniedAndReboots() {
        var loginCount = 0
        var boardCount = 0
        val rpcCalls = mutableListOf<String>()
        val client = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    rpcCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") -> {
                            loginCount += 1
                            """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok$loginCount"}]}"""
                        }
                        sent.contains(""""system","board"""") -> {
                            boardCount += 1
                            if (boardCount == 1) {
                                """{"jsonrpc":"2.0","id":1,"error":{"code":-32002,"message":"Access denied"}}"""
                            } else {
                                """{"jsonrpc":"2.0","id":1,"result":[0,{"hostname":"OpenWrt","model":"Test"}]}"""
                            }
                        }
                        sent.contains(""""system","reboot"""") ->
                            """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val board = kotlinx.coroutines.runBlocking {
            client.fetchBoardAndInfo("http://192.168.1.1/ubus", "root", "pw")
        }
        assertEquals("OpenWrt", board.hostname)
        assertEquals(2, loginCount)
        assertTrue(rpcCalls.any { it.contains("tok2") && it.contains(""""system","board"""") })

        val rebootMsg = kotlinx.coroutines.runBlocking {
            client.rebootSystem("http://192.168.1.1/ubus", "root", "pw")
        }
        assertTrue(rebootMsg.contains("reboot"))
        assertTrue(rpcCalls.any { it.contains(""""system","reboot"""") })

        kotlinx.coroutines.runBlocking {
            client.fetchBoardAndInfo("http://192.168.1.1/ubus", "root", "pw")
        }
        assertEquals(3, loginCount)
    }

    @Test
    fun auditFixesCoverUbusContextLoginSerializationPortainerCancelAndSshPrompt() {
        // 1. Persistent Access denied must include obj.method and rpcd hint.
        val deniedClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    val reply = if (sent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"error":{"code":-32002,"message":"Access denied"}}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        val deniedErr = runCatching {
            kotlinx.coroutines.runBlocking {
                deniedClient.restartInterface("http://192.168.1.1/ubus", "root", "pw", "wan")
            }
        }.exceptionOrNull()
        assertNotNull(deniedErr)
        assertTrue(deniedErr!!.message.orEmpty().contains("network.interface.wan.restart"))
        assertTrue(deniedErr.message.orEmpty().contains("rpcd ACL"))

        // 2. Keyboard-interactive prompt must reject echoed or multi-prompt challenges.
        assertTrue(ArmbianSshClient.isSafeSinglePasswordPrompt(arrayOf("Password: "), booleanArrayOf(false)))
        assertFalse(ArmbianSshClient.isSafeSinglePasswordPrompt(arrayOf("OTP: "), booleanArrayOf(true)))
        assertFalse(ArmbianSshClient.isSafeSinglePasswordPrompt(arrayOf("User:", "Pass:"), booleanArrayOf(true, false)))
        assertFalse(ArmbianSshClient.isSafeSinglePasswordPrompt(null, null))

        // 3. Portainer recreate rollback runs even when cancelled after stopping/renaming old container.
        val actions = java.util.Collections.synchronizedList(mutableListOf<String>())
        val pClient = PortainerClient { uri ->
            val path = uri.rawPath
            val respBody = when {
                path.endsWith("/containers/old1/json") ->
                    """{"Name":"/app","State":{"Running":true},"Config":{"Image":"alpine:latest"},"HostConfig":{"NetworkMode":"bridge"}}"""
                path.endsWith("/images/create") -> """{"status":"ok"}"""
                path.endsWith("/containers/create") -> """{"Id":"new1"}"""
                else -> "{}"
            }
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, respBody) {
                override fun getResponseCode(): Int {
                    actions += "$requestMethod $path"
                    if (path.endsWith("/containers/new1/start")) {
                        throw kotlinx.coroutines.CancellationException("caller cancelled")
                    }
                    return 200
                }
            }
        }
        val item = com.dev.hearth.data.model.DockerContainerItem("old1", "app", "alpine:latest", "running", "Up", "", CriticalityKind.NONE)
        var cancelled = false
        try {
            kotlinx.coroutines.runBlocking {
                pClient.recreateWithPull("http://192.168.1.10:9000", "key", 1, item) {}
            }
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(actions.any { it.contains("DELETE") && it.contains("/containers/new1") })
        assertTrue(actions.any { it.contains("/containers/old1/rename") })
        assertTrue(actions.any { it.contains("/containers/old1/start") })

        // 4. Parallel OpenWrt calls share one login session.
        val loginCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val sharedClient = OpenWrtUbusClient { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    val reply = if (sent.contains(""""session","login"""")) {
                        Thread.sleep(30L)
                        val n = loginCalls.incrementAndGet()
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"shared$n"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"hostname":"OpenWrt"}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        kotlinx.coroutines.runBlocking {
            val j1 = async(kotlinx.coroutines.Dispatchers.IO) {
                sharedClient.fetchBoardAndInfo("http://192.168.1.1/ubus", "root", "pw")
            }
            val j2 = async(kotlinx.coroutines.Dispatchers.IO) {
                sharedClient.fetchInterfaces("http://192.168.1.1/ubus", "root", "pw")
            }
            j1.await()
            j2.await()
        }
        assertEquals(1, loginCalls.get())

        // 5. Parallel Pi-hole 401 retries reuse one fresh session token.
        val phLogins = java.util.concurrent.atomic.AtomicInteger(0)
        val phAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val first401Latch = java.util.concurrent.CountDownLatch(2)
        val phClient = PiholeV6Client { uri ->
            val path = uri.rawPath
            when {
                path.endsWith("/api/auth") -> {
                    Thread.sleep(30L)
                    val n = phLogins.incrementAndGet()
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"session":{"valid":true,"sid":"sid$n","csrf":"c$n"}}""")
                }
                path.endsWith("/api/dns/blocking") ->
                    FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"blocking":"enabled"}""")
                else -> {
                    val n = phAttempts.incrementAndGet()
                    if (n <= 2) {
                        first401Latch.countDown()
                        first401Latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        FakeHttpUrlConnection(uri, mutableMapOf(), 401, "{}")
                    } else {
                        FakeHttpUrlConnection(uri, mutableMapOf(), 200, """{"queries":{"total":10,"blocked":2,"percent_blocked":20.0},"clients":{"active":1},"gravity":{"domains_being_blocked":100}}""")
                    }
                }
            }
        }
        kotlinx.coroutines.runBlocking {
            val p1 = async(kotlinx.coroutines.Dispatchers.IO) {
                phClient.fetchSummary("http://192.168.1.2", "pw")
            }
            val p2 = async(kotlinx.coroutines.Dispatchers.IO) {
                phClient.fetchSummary("http://192.168.1.2", "pw")
            }
            p1.await()
            p2.await()
        }
        assertEquals(2, phLogins.get())
    }

    @Test
    fun backupCodecEncryptsRoundTripsAndRejectsBadInputs() {
        val sample = com.dev.hearth.data.storage.HearthBackupData(
            config = com.dev.hearth.data.model.DeviceEndpointConfig(
                ontUrl = "http://192.168.100.1",
                switchUrl = "http://192.168.1.5",
                openWrtWebUrl = "http://192.168.1.1",
                openWrtUbusUrl = "http://192.168.1.1/ubus",
                armbianSshTarget = "root@192.168.1.10:22",
                portainerUrl = "http://192.168.1.10:9000",
                portainerEndpointId = 3,
                piholeUrl = "http://192.168.1.10:8080",
                adGuardUrl = "http://192.168.1.10:8085",
                adGuardUsername = "admin",
                openWrtUsername = "root",
            ),
            secrets = com.dev.hearth.data.model.HearthSecrets(
                portainerApiKey = "ptr_secret_token",
                piholePassword = "pihole_app_password",
                adGuardPassword = "adguard_password",
                openWrtPassword = "openwrt_password",
                armbianSshPassword = "armbian_ssh_password",
                armbianSshPrivateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----",
                armbianSshKeyPassphrase = "key_pass",
                openWrtSshPrivateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nxyz\n-----END OPENSSH PRIVATE KEY-----",
                openWrtSshKeyPassphrase = "ow_pass",
            ),
            themePreference = com.dev.hearth.data.model.ThemePreference.DARK,
            dynamicColor = true,
            terminalFontSizeSp = 9.5f,
            notificationSettings = com.dev.hearth.data.model.NotificationSettings(
                dockerUpdatesEnabled = true,
                dhcpNewDeviceEnabled = true,
                nodeDownEnabled = false,
                intervalMinutes = 30,
            ),
            appLockSettings = com.dev.hearth.data.model.AppLockSettings(
                enabled = true,
                autoLockSeconds = 60,
                blockScreenshots = true,
            ),
            knownHosts = mapOf(
                "192.168.1.10:22" to com.dev.hearth.data.model.SshKnownHost("192.168.1.10:22", "ssh-ed25519", "SHA256:abc"),
            ),
            sshHistory = listOf("armbian-upgrade", "docker ps"),
        )

        val encrypted = com.dev.hearth.data.storage.HearthBackupCodec.encryptBackup(sample, "correct-horse-99", iterations = 50_000)
        val envelopeText = encrypted.toString(Charsets.UTF_8)
        assertFalse(envelopeText.contains("ptr_secret_token"))
        assertFalse(envelopeText.contains("pihole_app_password"))
        assertFalse(envelopeText.contains("BEGIN OPENSSH PRIVATE KEY"))

        val restored = com.dev.hearth.data.storage.HearthBackupCodec.decryptBackup(encrypted, "correct-horse-99")
        assertEquals(sample.config, restored.config)
        assertEquals(sample.secrets, restored.secrets)
        assertEquals(sample.themePreference, restored.themePreference)
        assertEquals(sample.dynamicColor, restored.dynamicColor)
        assertEquals(9.5f, restored.terminalFontSizeSp, 0.001f)
        assertEquals(sample.notificationSettings, restored.notificationSettings)
        assertEquals(sample.appLockSettings, restored.appLockSettings)
        assertEquals(sample.knownHosts, restored.knownHosts)
        assertEquals(sample.sshHistory, restored.sshHistory)

        assertThrowsIo { com.dev.hearth.data.storage.HearthBackupCodec.decryptBackup(encrypted, "wrong-passphrase") }
        assertThrowsIo { com.dev.hearth.data.storage.HearthBackupCodec.encryptBackup(sample, "short") }
        assertThrowsIo { com.dev.hearth.data.storage.HearthBackupCodec.decryptBackup(ByteArray(com.dev.hearth.data.storage.HearthBackupCodec.MAX_BACKUP_BYTES + 1), "correct-horse-99") }

        val tampered = envelopeText.replaceFirst("\"iterations\":50000", "\"iterations\":50001").toByteArray(Charsets.UTF_8)
        assertThrowsIo { com.dev.hearth.data.storage.HearthBackupCodec.decryptBackup(tampered, "correct-horse-99") }
    }

    @Test
    fun dockerUpdateCacheAndAutoCheckPolicyWork() {
        val sample = mapOf(
            "c1" to com.dev.hearth.data.model.ImageUpdateInfo(
                status = ImageUpdateStatus.UPDATE_AVAILABLE,
                localDigest = "sha256:111",
                remoteDigest = "sha256:222",
                message = "Newer image available",
            ),
            "c2" to com.dev.hearth.data.model.ImageUpdateInfo(
                status = ImageUpdateStatus.UP_TO_DATE,
                localDigest = "sha256:333",
                remoteDigest = "sha256:333",
            ),
        )
        val encoded = com.dev.hearth.data.storage.HearthStore.encodeCachedDockerUpdates(3, sample)
        val decoded = com.dev.hearth.data.storage.HearthStore.decodeCachedDockerUpdates(encoded, expectedEndpointId = 3)
        assertEquals(3 to sample, decoded)
        assertNull(com.dev.hearth.data.storage.HearthStore.decodeCachedDockerUpdates(encoded, expectedEndpointId = 4))
        assertNull(com.dev.hearth.data.storage.HearthStore.decodeCachedDockerUpdates("not-json"))
        val withUnknownStatus = """{"ep":3,"items":{"c1":{"s":"UP_TO_DATE"},"c2":{"s":"REMOVED_STATUS"}}}"""
        val partial = com.dev.hearth.data.storage.HearthStore.decodeCachedDockerUpdates(withUnknownStatus, expectedEndpointId = 3)
        assertEquals(1, partial?.second?.size)
        assertEquals(ImageUpdateStatus.UP_TO_DATE, partial?.second?.get("c1")?.status)

        val interval = HearthViewModel.AUTO_DOCKER_UPDATE_CHECK_INTERVAL_MS
        val cooldown = HearthViewModel.FAILED_UPDATE_CHECK_COOLDOWN_MS
        assertTrue(HearthViewModel.shouldAutoCheckDockerUpdates(0L, 5_000L, hasCachedResults = true))
        assertTrue(HearthViewModel.shouldAutoCheckDockerUpdates(4_000L, 5_000L, hasCachedResults = false))
        assertFalse(HearthViewModel.shouldAutoCheckDockerUpdates(10_000L, 10_000L + interval - 1L, hasCachedResults = true))
        assertTrue(HearthViewModel.shouldAutoCheckDockerUpdates(10_000L, 10_000L + interval, hasCachedResults = true))
        assertTrue(HearthViewModel.shouldAutoCheckDockerUpdates(20_000L, 10_000L, hasCachedResults = true))
        assertFalse(HearthViewModel.shouldAutoCheckDockerUpdates(0L, 10_000L + cooldown - 1L, hasCachedResults = false, lastFailedMs = 10_000L))
        assertTrue(HearthViewModel.shouldAutoCheckDockerUpdates(0L, 10_000L + cooldown, hasCachedResults = false, lastFailedMs = 10_000L))

        assertEquals("", HearthViewModel.formatUpdateCheckSummary(emptyMap(), 10))
        assertEquals("1 container(s) have a newer image.", HearthViewModel.formatUpdateCheckSummary(sample, 2))
        assertEquals(
            "All checked images are up to date.",
            HearthViewModel.formatUpdateCheckSummary(
                mapOf("c2" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.UP_TO_DATE)),
                1,
            ),
        )
        assertEquals(
            "1 update(s) available, 1 check(s) failed.",
            HearthViewModel.formatUpdateCheckSummary(
                mapOf(
                    "c1" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.UPDATE_AVAILABLE),
                    "c2" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.ERROR),
                ),
                2,
            ),
        )
    }

    @Test
    fun changelogEntriesAndVersionMatchingWork() {
        assertTrue(com.dev.hearth.ui.HearthChangelog.releases.isNotEmpty())
        assertTrue(com.dev.hearth.ui.HearthChangelog.releases.all { it.version.isNotBlank() && it.changes.isNotEmpty() })
        assertTrue(com.dev.hearth.ui.HearthChangelog.matchesInstalledVersion("1.0.1", "1.0.1"))
        assertTrue(com.dev.hearth.ui.HearthChangelog.matchesInstalledVersion("1.0.1", "1.0.1-ci.6.4475398"))
        assertTrue(com.dev.hearth.ui.HearthChangelog.matchesInstalledVersion("v1.0.1", "1.0.1-debug"))
        assertFalse(com.dev.hearth.ui.HearthChangelog.matchesInstalledVersion("1.0.0", "1.0.1-ci.6.4475398"))
    }

    @Test
    fun preReleaseAuditRegressionsStayFixed() {
        // 1. LabHttp IPv6 / numeric host guard + fragment/query stripping.
        assertFalse(LabHttp.isPrivateOrLocalHost("2606:4700:4700::1111"))
        assertFalse(LabHttp.isPrivateOrLocalHost("[2001:4860:4860::8888]"))
        assertFalse(LabHttp.isPrivateOrLocalHost("fc::1"))
        assertFalse(LabHttp.isPrivateOrLocalHost("134744072"))
        assertFalse(LabHttp.isPrivateOrLocalHost("0x08080808"))
        assertFalse(LabHttp.isPrivateOrLocalHost("::ffff:8.8.8.8"))
        assertTrue(LabHttp.isPrivateOrLocalHost("fd00::1"))
        assertTrue(LabHttp.isPrivateOrLocalHost("fe80::1%wlan0"))
        assertTrue(LabHttp.isPrivateOrLocalHost("febf::42"))
        assertTrue(LabHttp.isPrivateOrLocalHost("::1"))
        assertTrue(LabHttp.isPrivateOrLocalHost("::ffff:192.168.1.10"))
        assertTrue(LabHttp.isPrivateOrLocalHost("openwrt"))
        assertThrowsIo { LabHttp.parseApiUri("http://[2606:4700:4700::1111]/api") }
        assertEquals("http://192.168.1.10:9000", LabHttp.normalizeBaseUrl("http://192.168.1.10:9000/#!/home"))
        assertEquals("https://lab.example.com/portainer", LabHttp.normalizeBaseUrl("https://lab.example.com/portainer/?tab=1#top"))

        // 2. RegistryUpdateChecker cross-origin redirect keeps Authorization on retry against finalUri.
        val remoteDigest = "sha256:" + "a".repeat(64)
        val localDigest = "sha256:" + "b".repeat(64)
        val seenRequests = mutableListOf<Pair<String, String?>>()
        val regInfo = kotlinx.coroutines.runBlocking {
            RegistryUpdateChecker.checkImageUpdate(
                imageName = "lscr.io/linuxserver/plex:latest",
                localRepoDigests = listOf("lscr.io/linuxserver/plex@$localDigest"),
            ) { uri ->
                val captured = mutableMapOf<String, String>()
                val urlStr = uri.toString()
                when {
                    uri.host == "lscr.io" -> FakeHttpUrlConnection(
                        uri = uri,
                        headersCaptured = captured,
                        code = 302,
                        body = "",
                        responseHeaders = mapOf("Location" to listOf("https://ghcr.io/v2/linuxserver/plex/manifests/latest")),
                        onConnect = { seenRequests += urlStr to captured["Authorization"] },
                    )
                    uri.host == "ghcr.io" && uri.path == "/token" -> FakeHttpUrlConnection(
                        uri = uri,
                        headersCaptured = captured,
                        code = 200,
                        body = """{"token":"anon_tok_123"}""",
                        onConnect = { seenRequests += urlStr to captured["Authorization"] },
                    )
                    uri.host == "ghcr.io" -> object : FakeHttpUrlConnection(
                        uri = uri,
                        headersCaptured = captured,
                        code = 200,
                        body = "",
                        responseHeaders = mapOf(
                            "WWW-Authenticate" to listOf(
                                """Bearer realm="https://ghcr.io/token",service="ghcr.io",scope="repository:linuxserver/plex:pull"""",
                            ),
                            "Docker-Content-Digest" to listOf(remoteDigest),
                        ),
                    ) {
                        override fun getResponseCode(): Int {
                            val auth = captured["Authorization"]
                            seenRequests += urlStr to auth
                            return if (auth == "Bearer anon_tok_123") 200 else 401
                        }
                    }
                    else -> throw IOException("Unexpected host: $uri")
                }
            }
        }
        assertEquals(ImageUpdateStatus.UPDATE_AVAILABLE, regInfo.status)
        assertTrue(seenRequests.any { it.first.startsWith("https://ghcr.io/v2/") && it.second == "Bearer anon_tok_123" })

        // 3. PortainerClient.decodeDockerLogs handles truncated frame & huge frameLen without garbage or crash.
        val truncated = byteArrayOf(
            1, 0, 0, 0, 0, 0, 0, 5, 'h'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte(),
            1, 0, 0, 0, 0, 0, 0, 9, 'w'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(),
        )
        val decodedTrunc = PortainerClient.decodeDockerLogs(truncated)
        assertEquals("hellowor", decodedTrunc)
        assertFalse(decodedTrunc.contains("[B@"))
        val overflowFrame = byteArrayOf(
            1, 0, 0, 0, 0, 0, 0, 2, 'o'.code.toByte(), 'k'.code.toByte(),
            1, 0, 0, 0, 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), '!'.code.toByte(),
        )
        assertEquals("ok!", PortainerClient.decodeDockerLogs(overflowFrame))

        // 4. PortainerClient.buildRecreatePayload strips conflicting keys for container:<id> & host UTS modes.
        val containerNetInspect = LabHttp.json.parseToJsonElement(
            """{
                "Config": {"Image":"app:latest","Hostname":"abc","Domainname":"local","ExposedPorts":{"80/tcp":{}}},
                "HostConfig": {"NetworkMode":"container:gluetun"}
            }""",
        ).jsonObject
        val containerNetPayload = LabHttp.json.parseToJsonElement(
            PortainerClient.buildRecreatePayload(containerNetInspect),
        ).jsonObject
        assertFalse("Hostname" in containerNetPayload)
        assertFalse("Domainname" in containerNetPayload)
        assertFalse("ExposedPorts" in containerNetPayload)

        val hostUtsInspect = LabHttp.json.parseToJsonElement(
            """{
                "Config": {"Image":"app:latest","Hostname":"abc","Domainname":"local","ExposedPorts":{"80/tcp":{}}},
                "HostConfig": {"NetworkMode":"bridge","UTSMode":"host"}
            }""",
        ).jsonObject
        val hostUtsPayload = LabHttp.json.parseToJsonElement(
            PortainerClient.buildRecreatePayload(hostUtsInspect),
        ).jsonObject
        assertFalse("Hostname" in hostUtsPayload)
        assertFalse("Domainname" in hostUtsPayload)
        assertTrue("ExposedPorts" in hostUtsPayload)

        // 5. OpenWrt DNS validation rejects non-IPv4 hex words and IPv6 in DHCPv4 option 6.
        assertThrowsIo { OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), "bad") }
        assertThrowsIo { OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), "19216811") }
        assertThrowsIo { OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), ":::") }
        assertThrowsIo { OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), "2001:4860:4860::8888") }

        // 6. OpenWrt refuses down/up fallback on lan when atomic restart is unavailable.
        val lanCalls = mutableListOf<String>()
        val lanClient = OpenWrtUbusClient(uciSettleDelayMs = 0L) { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getInputStream(): java.io.InputStream {
                    val sent = buf.toString(Charsets.UTF_8.name())
                    lanCalls += sent
                    val reply = when {
                        sent.contains(""""session","login"""") ->
                            """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                        sent.contains(""""network.interface.lan","restart"""") ->
                            """{"jsonrpc":"2.0","id":1,"result":[2]}"""
                        else -> """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                lanClient.restartInterface("http://192.168.1.1/ubus", "root", "pw", "lan")
            }
        }
        assertFalse(lanCalls.any { it.contains(""""network.interface.lan","down"""") })

        // 7. OpenWrt reverts staged UCI edits if uci.apply throws (e.g. HTTP 500).
        val exRevertCalls = mutableListOf<String>()
        val exRevertClient = OpenWrtUbusClient(uciSettleDelayMs = 0L) { uri ->
            val buf = java.io.ByteArrayOutputStream()
            object : FakeHttpUrlConnection(uri, mutableMapOf(), 200, "{}") {
                private var lastSent = ""
                override fun getOutputStream(): java.io.OutputStream = buf
                override fun getResponseCode(): Int {
                    lastSent = buf.toString(Charsets.UTF_8.name())
                    exRevertCalls += lastSent
                    return if (lastSent.contains(""""uci","apply"""")) 500 else 200
                }
                override fun getInputStream(): java.io.InputStream {
                    val reply = if (lastSent.contains(""""session","login"""")) {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{"ubus_rpc_session":"tok"}]}"""
                    } else {
                        """{"jsonrpc":"2.0","id":1,"result":[0,{}]}"""
                    }
                    return reply.toByteArray(Charsets.UTF_8).inputStream()
                }
            }
        }
        assertThrowsIo {
            kotlinx.coroutines.runBlocking {
                exRevertClient.setFirewallEnabled("http://192.168.1.1/ubus", "root", "pw", "cfg03off", "Block-Guest", false)
            }
        }
        assertTrue(exRevertCalls.any { it.contains(""""uci","revert"""") && it.contains(""""config":"firewall"""") })

        // 8. Terminal password prompt detection, secret toString redaction, backward clock, UNKNOWN summary.
        assertTrue(com.dev.hearth.ui.isPasswordPromptActive("[sudo] password for rezky: "))
        assertTrue(com.dev.hearth.ui.isPasswordPromptActive("Enter passphrase for key '/root/.ssh/id_ed25519':"))
        assertFalse(com.dev.hearth.ui.isPasswordPromptActive("root@armbian:~# ls -la"))
        val secretStr = com.dev.hearth.data.model.HearthSecrets(portainerApiKey = "ptr_top_secret").toString()
        assertFalse(secretStr.contains("ptr_top_secret"))
        val backupSecretStr = com.dev.hearth.data.model.BackupSecretsDto(openWrtPassword = "ow_secret").toString()
        assertFalse(backupSecretStr.contains("ow_secret"))
        assertTrue(com.dev.hearth.data.network.HearthMonitorWorker.shouldRunDockerCheck(20_000L, 10_000L))
        assertEquals(
            "Unable to check digests for these images.",
            HearthViewModel.formatUpdateCheckSummary(
                mapOf("c1" to com.dev.hearth.data.model.ImageUpdateInfo(ImageUpdateStatus.UNKNOWN)),
                totalContainers = 2,
            ),
        )
    }

    private open class FakeHttpUrlConnection(
        uri: URI,
        private val headersCaptured: MutableMap<String, String>,
        private val code: Int,
        private val body: String,
        private val responseHeaders: Map<String, List<String>> = emptyMap(),
        private val onConnect: (String) -> Unit = {},
    ) : java.net.HttpURLConnection(uri.toURL()) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun setRequestProperty(key: String, value: String) {
            headersCaptured[key] = value
        }
        override fun getRequestProperty(key: String): String? = headersCaptured[key]
        override fun getOutputStream(): java.io.OutputStream = java.io.ByteArrayOutputStream()
        override fun getResponseCode(): Int {
            onConnect(requestMethod)
            return code
        }
        override fun getHeaderField(name: String): String? =
            responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
        override fun getHeaderFields(): Map<String, List<String>> = responseHeaders
        override fun getInputStream(): java.io.InputStream = body.toByteArray(Charsets.UTF_8).inputStream()
        override fun getErrorStream(): java.io.InputStream = body.toByteArray(Charsets.UTF_8).inputStream()
    }

    private fun assertThrowsIo(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Expected IOException to be thrown", threw)
    }
}
