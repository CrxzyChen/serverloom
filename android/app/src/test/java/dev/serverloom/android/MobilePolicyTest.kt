package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MobilePolicyTest {
    private val host =
        Host(
            name = "demo",
            host = "example.invalid",
            user = "operator",
            pins = listOf("a"),
            keyBox = "wrapped",
        )

    @Test
    fun migrateVersionOneWithoutChangingTargetOrKey() {
        val old = Inventory(listOf(host)).json().put("schema", 1)
        old.remove("limits")
        val migrated = Inventory.read(old)
        assertEquals(host, migrated.hosts.single())
        assertEquals(defaults, migrated.metrics)
        assertEquals(2, migrated.json().getInt("schema"))
        assertEquals(migrated, Inventory.read(migrated.json()))
        assertThrows(IllegalArgumentException::class.java) { Inventory.read(old.put("schema", 3)) }
    }

    @Test
    fun importedPublicKeysReachSshAfterRestartWithoutCredentialsOrNotes() {
        val imported = host.copy(hostBlobs = listOf("public-key"), notes = "local note")
        val restored = Inventory.read(Inventory(listOf(imported)).json()).hosts.single()
        val target = restored.target()
        assertEquals(imported.hostBlobs, target.getJSONArray("hostBlobs").strings())
        assertEquals(imported.pins, target.getJSONArray("pins").strings())
        assertFalse(target.has("keyBox") || target.has("notes") || target.has("key"))
        val legacy = imported.json().apply { remove("hostBlobs") }
        assertEquals(imported.copy(hostBlobs = emptyList()), Host.read(legacy))
    }

    @Test
    fun supplementOnlyTheMissingIdentityOnTheMatchingConnection() {
        val local =
            host.copy(
                name = "手机名称",
                group = "手机分组",
                notes = "本机备注",
                keyBox = "",
                hostBlobs = listOf("trusted"),
            )
        val incoming =
            host.copy(
                id = local.id,
                name = "电脑名称",
                notes = "电脑备注",
                encrypted = true,
                hostBlobs = listOf("trusted"),
            )
        val row = ImportRow(incoming, local, false, "")
        val restored = row.forMissingKey(local).host
        assertNotEquals(local.revision, restored.revision)
        assertEquals(
            local.copy(keyBox = incoming.keyBox, revision = restored.revision, encrypted = true),
            restored,
        )
        for (invalid in
            listOf(
                row.copy(conflict = true),
                row.copy(duplicate = null),
                row.copy(host = incoming.copy(id = newId())),
                row.copy(host = incoming.copy(user = "other")),
                row.copy(host = incoming.copy(host = "another.invalid")),
                row.copy(host = incoming.copy(port = 2222)),
                row.copy(host = incoming.copy(pins = listOf("b"))),
                row.copy(host = incoming.copy(keyBox = "")),
            )) {
            assertThrows(IllegalArgumentException::class.java) { invalid.forMissingKey(local) }
        }
        val bound = local.copy(keyBox = "already-bound")
        assertThrows(IllegalArgumentException::class.java) {
            row.copy(duplicate = bound).forMissingKey(bound)
        }
    }

    @Test
    fun preservePinBoundariesAcrossAccounts() {
        val other = host.copy(id = newId(), user = "second", pins = listOf("b"))
        assertTrue(other.conflictsWith(host))
        assertFalse(other.copy(port = 2222).conflictsWith(host))
        assertFalse(other.copy(pins = listOf("a", "b")).conflictsWith(host))
        assertTrue(host.sameAccess(host.copy(name = "different", notes = "local")))
        assertFalse(host.sameAccess(other))
        assertFalse(host.sameAccess(host.copy(keyBox = "different")))
    }

    @Test
    fun cachedValuesNeverLookLive() {
        val old =
            Status(
                "ok",
                "ok",
                at = 1100,
                sample = 1098,
                interval = 5,
                readings = mapOf("disk" to 97.0),
                devices = mapOf("disk" to "/"),
            )
        assertEquals("磁盘超限", old.label(defaults, 1104))
        assertTrue(old.expired(1129))
        val data = encodeSnapshots(listOf(host), mapOf(host.id to old))
        assertFalse(data.toString().contains("wrapped"))
        val cached = readSnapshots(listOf(host), data).getValue(host.id)
        assertTrue(cached.expired(1101))
        assertEquals("上次读数", cached.label(defaults, 1101))
        assertTrue(readSnapshots(listOf(host.copy(revision = newId())), data).isEmpty())
        val fallback = Status("timeout", "超时", at = 1300).fallback(cached)
        assertEquals(1100L, fallback.at)
        assertEquals("查询超时", fallback.label(defaults, 1301))
        assertEquals(97.0, fallback.readings["disk"])
        assertFalse(Status("ok", "ok", at = 1200, sample = 1140, interval = 30).expired(1200))
    }

    @Test
    fun typedLimitsAndSafeRounding() {
        val cpu = defaults.first()
        assertEquals("<90%", cpu.display(89.9999))
        assertEquals(">80%", cpu.display(80.0001))
        assertEquals("0%", cpu.display(0.0))
        assertEquals("<0.01 Mbps", defaults.last().display(.0001))
        assertEquals("—", cpu.display(null))
        assertFalse(cpu.copy(high = 101.0).validate())
        assertFalse(cpu.copy(clear = 90.0).validate())
        assertFalse(cpu.copy(clear = Double.NaN).validate())
        assertTrue(defaults.all(Metric::validate))
    }

    @Test
    fun exportedDiagnosticUsesNoRemoteText() {
        val secret = "never-copy-this"
        val row =
            Status(
                "ok",
                secret,
                1000,
                998,
                5,
                mapOf("disk" to 98.15),
                mapOf("disk" to "/$secret"),
                mounts = listOf("/$secret"),
                interfaces = listOf(secret),
                version = secret,
            )
        val output = diagnostic(row, defaults.map { it.copy(label = secret) }, 1003)
        assertFalse(output.contains(secret))
        assertTrue(output.contains("98.15%"))
        assertTrue(output.contains("达到阈值"))
    }

    @Test
    fun riskyPasteRequiresReview() {
        assertFalse(riskyPaste("printf 中文"))
        listOf(
                "\r",
                "\n",
                "\t",
                "\u001b",
                "\u0003",
                "\u0085",
                "\u2028",
                "\u202e",
                "\u2066",
                "\u200e",
                "\ufeff",
            )
            .forEach {
                assertTrue(riskyPaste("text" + it))
                assertNotEquals(it, visibleControl(it))
            }
    }

    private fun event(seq: Int, at: Int, kind: String = "alert", since: Int = at): JSONObject {
        val e =
            JSONObject()
                .put("id", host.id)
                .put("revision", host.revision)
                .put("seq", seq)
                .put("rule", "cpu")
                .put("kind", kind)
                .put("at", at)
                .put("since", since)
                .put("value", 92)
        return JSONObject()
            .put("sent", at + 1)
            .put("state", "online")
            .put("epoch", "one")
            .put("events", JSONArray().put(e))
    }

    @Test
    fun replayAndLateAlertKeepReadState() {
        val s = JSONObject()
        val r = event(2, 120, "recovery", 60)
        val a = event(1, 60)
        assertTrue(mergeInbox(s, listOf(r)).single().recovery)
        s.getJSONArray("events").getJSONObject(0).put("read", true)
        assertTrue(mergeInbox(s, listOf(a, r, a)).isEmpty())
        val retained = s.getJSONArray("events").mapObjects(Incident::read)
        assertEquals(2, retained.size)
        assertTrue(retained.first().read)
        assertEquals(121, s.getInt("sent"))
        assertNull(retained.first().match(listOf(host.copy(revision = newId()))))
        assertEquals(host, retained.first().match(listOf(host)))
    }

    @Test
    fun retentionAndEpochResets() {
        val s = JSONObject()
        val rows = (1..206).map { event(it, it + 100) }
        assertEquals(200, mergeInbox(s, rows).size)
        assertTrue(mergeInbox(s, rows).isEmpty())
        assertEquals(200, s.getJSONArray("events").length())
        assertEquals(1, mergeInbox(s, listOf(event(206, 400).put("epoch", "two"))).size)
        assertTrue(mergeInbox(s, listOf(event(1, 101))).isEmpty())
    }
}
