package io.github.bogdanr.polyorama.core.cluster

import io.github.bogdanr.polyorama.core.api.Credentials
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClusterConfigTest {
    /** A node: its document and clock, writing as [id]. */
    private class Node(val id: String, var now: Long) {
        val hlc = Hlc { now }
        val doc = ConfigDoc()
        fun put(k: String, v: String?) = Entry(k, v, hlc.next(id)).also { doc.merge(it) }
        fun receive(from: Node) { for (e in from.doc.entries()) hlc.observe(e.ver); doc.mergeAll(from.doc.entries()) }
    }

    @Test
    fun differentKeysEditedConcurrentlyAreBothKept() {
        val a = Node("aaaa", 1000); val b = Node("bbbb", 1000)
        a.put("set.tz", "Europe/Bucharest")
        b.put("set.lang", "ro")
        a.receive(b); b.receive(a)
        assertEquals("Europe/Bucharest", b.doc.get("set.tz"))
        assertEquals("ro", a.doc.get("set.lang"))
        assertEquals(a.doc.digest(), b.doc.digest())
    }

    @Test
    fun sameKeyConvergesWhateverTheMergeOrder() {
        val a = Node("aaaa", 5000); val b = Node("bbbb", 5000); val c = Node("cccc", 4000)
        val ea = a.put("set.idle", "clock")
        val eb = b.put("set.idle", "black") // same ms and counter: the writer id breaks the tie
        val ec = c.put("set.idle", "ambient")
        val orders = listOf(listOf(ea, eb, ec), listOf(ec, eb, ea), listOf(eb, ec, ea))
        val results = orders.map { o -> ConfigDoc().also { d -> d.mergeAll(o) }.get("set.idle") }
        assertEquals(listOf("black", "black", "black"), results)
    }

    @Test
    fun tombstoneIsNotResurrectedByAStaleNode() {
        val a = Node("aaaa", 1000); val b = Node("bbbb", 1000)
        a.put("member.cccc", "name=x"); b.receive(a)
        a.now = 2000; a.put("member.cccc", null)
        // b never saw the delete and pushes its old copy back.
        a.receive(b)
        assertNull(a.doc.get("member.cccc"))
        b.receive(a)
        assertNull(b.doc.get("member.cccc"))
        assertTrue(b.doc.entry("member.cccc")!!.deleted)
    }

    @Test
    fun aClipsEditFollowsItsRenameAndASeededOneNeverBeatsARealOne() {
        // Any file name is a key: the codec escapes it.
        val name = "a b;c=é|100%.mp4"
        val a = Node("aaaa", 1000); val b = Node("bbbb", 1000)
        a.put(Keys.video(name), "c=0,0,1,1;t=2,9")
        assertEquals("c=0,0,1,1;t=2,9", ConfigDoc.decode(a.doc.encode()).get("video.$name"))
        b.receive(a)
        // The rename is one write: the old key goes, the new one takes its value.
        a.now = 2000
        a.put(Keys.video(name), null); a.put(Keys.video("new.mp4"), "c=0,0,1,1;t=2,9")
        b.receive(a); a.receive(b)
        assertNull(b.doc.get(Keys.video(name)))
        assertEquals("c=0,0,1,1;t=2,9", b.doc.get(Keys.video("new.mp4")))
        assertEquals(a.doc.digest(), b.doc.digest())
        // A projector upgraded later offers its old per-projector values: a real edit and a delete both win.
        val late = ConfigDoc()
        late.merge(Entry(Keys.video("new.mp4"), "t=0,0", seedVersion("cccc")))
        late.merge(Entry(Keys.video(name), "t=0,0", seedVersion("cccc")))
        a.doc.mergeAll(late.entries())
        assertEquals("c=0,0,1,1;t=2,9", a.doc.get(Keys.video("new.mp4")))
        assertNull(a.doc.get(Keys.video(name)))
    }

    @Test
    fun partitionHealsToOneDocument() {
        val nodes = listOf(Node("aaaa", 1000), Node("bbbb", 1000), Node("cccc", 1000))
        val (a, b, c) = nodes
        a.put("set.tz", "Europe/Bucharest"); b.receive(a); c.receive(a)
        // c is cut off; edits on both sides.
        a.now = 2000; a.put("set.tz", "Europe/London")
        c.now = 2500; c.put("set.tz", "Europe/Paris")
        c.put("set.lang", "en")
        b.receive(a)
        assertNotEquals(a.doc.digest(), c.doc.digest())
        // Heal: anti-entropy between every pair.
        for (x in nodes) for (y in nodes) if (x !== y) x.receive(y)
        assertEquals(1, nodes.map { it.doc.digest() }.toSet().size)
        assertEquals("Europe/Paris", a.doc.get("set.tz")) // newer edit wins
        assertEquals("en", b.doc.get("set.lang"))
    }

    @Test
    fun hlcOrdersAnEditAfterWhatTheNodeHasSeenEvenWithALateClock() {
        val fast = Node("ffff", 10_000); val slow = Node("0000", 3_000) // slow clock 7 s behind
        fast.put("set.tz", "Europe/London")
        slow.receive(fast)
        slow.put("set.tz", "Europe/Bucharest") // a person edits after reading: must win
        fast.receive(slow)
        assertEquals("Europe/Bucharest", fast.doc.get("set.tz"))
    }

    @Test
    fun aWildFutureVersionDoesNotDragTheClock() {
        val n = Node("aaaa", 1_000)
        n.hlc.observe(Version(1_000 + Hlc.MAX_FUTURE_MS + 5, 0, "zzzz"))
        assertEquals(1_000, n.hlc.next("aaaa").ms)
    }

    @Test
    fun anEmptyValueIsAValueOnDiskAndBetweenPeers() {
        // p1, 2026-12-05: `assistant_model` set, then emptied; after the next start it read the old value again.
        val a = Node("aaaa", 1000); val b = Node("bbbb", 1000)
        a.put("set.fono_url", "http://192.168.0.10:11434")
        b.receive(a)
        a.now = 2000
        a.put("set.fono_url", "")
        assertEquals("", a.doc.get("set.fono_url"))
        // The peer hears it through the text form...
        b.doc.mergeAll(ConfigDoc.decodeEntries(a.doc.encode()))
        assertEquals("", b.doc.get("set.fono_url"), "the emptied value reached the peer")
        // ...and the writer still has it after reading its own file again.
        val again = ConfigDoc.decode(a.doc.encode())
        assertEquals("", again.get("set.fono_url"))
        assertEquals(a.doc.digest(), again.digest())
        assertEquals(a.doc.digest(), b.doc.digest())
        // So the old value has nowhere to come back from.
        again.mergeAll(b.doc.entries())
        assertEquals("", again.get("set.fono_url"))
    }

    @Test
    fun whiteSpaceAfterALineIsNotPartOfIt() {
        val v = Version(1000, 0, "aaaa").encode()
        val got = ConfigDoc.decodeEntries("e set.tz $v Europe%2FBucharest  \r\n  e set.lang $v ro\t\ne set.fono_url $v \ne set.immich_url $v   \ne set.x $v a b\ne set.gone $v ~\n")
        assertEquals(listOf("set.tz" to "Europe/Bucharest", "set.lang" to "ro", "set.fono_url" to "", "set.immich_url" to "", "set.gone" to null), got.map { it.key to it.value })
    }

    @Test
    fun aSettingClearedToItsEmptyDefaultIsADeletion() {
        // What every version of the app passes on: a deletion. An entry holding "" is dropped by older builds.
        for (k in listOf("fono_url", "immich_url", "frigate_url", "frigate_camera", "ntp_host", "music_favs", "favourites", "assistant_model_groq", "assistant_model_openrouter", "assistant_url", "assistant_can")) {
            assertNull(SettingsRegistry.stored(k, ""), k)
            assertEquals("", SettingsRegistry.byKey(k)!!.normalize(""), "$k may be emptied")
        }
        assertEquals("http://192.168.0.10:2283", SettingsRegistry.stored("immich_url", "http://192.168.0.10:2283"))
        assertEquals("ro", SettingsRegistry.stored("lang", "ro"))
        // No setting can be both empty and different from its default: a deletion never changes a meaning.
        for (d in SettingsRegistry.all) if (d.normalize("") == "") assertEquals("", d.default.orEmpty(), "${d.key} can be emptied, so its default must be empty")
        // A deleted entry reads as the default through the text form too.
        val a = Node("aaaa", 1000)
        a.put("set.fono_url", "http://192.168.0.10:11434")
        a.now = 2000
        a.put("set.fono_url", SettingsRegistry.stored("fono_url", ""))
        val back = ConfigDoc.decode(a.doc.encode())
        assertNull(back.get("set.fono_url"))
        assertTrue(back.entry("set.fono_url")!!.deleted)
    }

    @Test
    fun codecRoundTripsAndSkipsBadLines() {
        val n = Node("aaaa", 42)
        n.put("set.cluster_name", "Sală mare & hol\nlinia 2")
        n.put("presets", "book 3 aaaa\npreset x Y\n")
        n.put("member.bbbb", null)
        val text = n.doc.encode() + "garbage line\ne only three\n"
        val back = ConfigDoc.decode(text)
        assertEquals(n.doc.digest(), back.digest())
        assertEquals("Sală mare & hol\nlinia 2", back.get("set.cluster_name"))
        assertTrue(back.entry("member.bbbb")!!.deleted)
    }

    @Test
    fun registryNormalizesAndRefuses() {
        val tz = SettingsRegistry.byKey("tz")!!
        assertEquals("Europe/Bucharest", tz.normalize(" Europe/Bucharest "))
        assertNull(tz.normalize("Mars/Olympus"))
        assertEquals("ro", SettingsRegistry.byKey("lang")!!.normalize("RO"))
        assertNull(SettingsRegistry.byKey("idle_min")!!.normalize("500"))
        assertEquals("true", SettingsRegistry.byKey("auto_keystone")!!.normalize("on"))
        assertEquals("", SettingsRegistry.byKey("ntp_host")!!.normalize(""))
        assertNull(SettingsRegistry.byKey("ntp_host")!!.normalize("bad host"))
        assertEquals(SettingScope.UNIT, SettingsRegistry.byKey("brightness")!!.scope)
        assertEquals(SettingScope.CLUSTER, SettingsRegistry.byKey("tz")!!.scope)
        assertEquals(SettingScope.INHERIT, SettingsRegistry.byKey("alarm_warn_c")!!.scope)
        assertEquals("alarm_warn_c must be below alarm_crit_c", SettingsRegistry.check(mapOf("alarm_warn_c" to "90", "alarm_crit_c" to "85")))
        assertNull(SettingsRegistry.check(mapOf("alarm_warn_c" to "80", "alarm_crit_c" to "85")))
        // Standby plan v3: no guard setting; idle standby above the launcher's idle fade, or off.
        assertNull(SettingsRegistry.byKey("guard"))
        // Settings cleanup v1: ambient and remote retired; Mirror reads as Panorama.
        assertNull(SettingsRegistry.byKey("ambient"))
        assertNull(SettingsRegistry.byKey("remote"))
        // Lamp plan 2026-10-18: the Kinect's own wake/off timer became the cluster's lamp rule.
        assertEquals(setOf("ambient", "remote", "kinect_presence_wake", "kinect_presence_off_min", "assistant_model"), SettingsRegistry.RETIRED)
        assertNull(SettingsRegistry.byKey("kinect_presence_off_min"))
        assertEquals("10", SettingsRegistry.byKey("standby_idle_min")!!.default)
        val arrival = SettingsRegistry.byKey("presence_on")!!
        assertEquals(SettingScope.CLUSTER, arrival.scope)
        assertEquals("resume", arrival.default)
        assertEquals("light", arrival.normalize("LIGHT"))
        assertNull(arrival.normalize("wake"))
        val display = SettingsRegistry.byKey("display")!!
        assertEquals(listOf("spotlight", "panorama"), display.options)
        assertEquals("panorama", display.normalize("mirror"))
        assertEquals("panorama", display.normalize("MIRROR"))
        assertNull(display.normalize("sideways"))
        assertEquals(SettingScope.CLUSTER, SettingsRegistry.byKey("standby_idle_min")!!.scope)
        // 5..120, no "never" (lamp failsafes v1).
        assertNull(SettingsRegistry.byKey("standby_idle_min")!!.normalize("121"))
        assertNull(SettingsRegistry.byKey("standby_idle_min")!!.normalize("4"))
        assertNull(SettingsRegistry.byKey("standby_idle_min")!!.normalize("0"))
        assertEquals("120", SettingsRegistry.byKey("standby_idle_min")!!.normalize("120"))
        assertEquals("5", SettingsRegistry.byKey("standby_idle_min")!!.normalize("5"))
        // "Fade after" is never refused: it follows "Lamp off after" down.
        assertNull(SettingsRegistry.check(mapOf("standby_idle_min" to "5", "idle_min" to "5")))
        assertEquals(mapOf("idle_min" to "2"), SettingsRegistry.fit(mapOf("standby_idle_min" to "5", "idle_min" to "5")))
        assertEquals(mapOf("idle_min" to "5"), SettingsRegistry.fit(mapOf("standby_idle_min" to "10", "idle_min" to "30")))
        assertEquals(mapOf("idle_min" to "90"), SettingsRegistry.fit(mapOf("standby_idle_min" to "120", "idle_min" to "120")))
        assertEquals(emptyMap(), SettingsRegistry.fit(mapOf("standby_idle_min" to "5", "idle_min" to "0")))
        assertEquals(emptyMap(), SettingsRegistry.fit(mapOf("standby_idle_min" to "30", "idle_min" to "5")))
        // An old stored "never" is 120 min, so a long fade still fits under it.
        assertEquals(emptyMap(), SettingsRegistry.fit(mapOf("standby_idle_min" to "0", "idle_min" to "60")))
        assertEquals(2, SettingsRegistry.fitIdle(5, "5"))
    }

    private val rnd = Random(7)
    private val secret = Identity.newSecret(rnd)

    @Test
    fun signedPeerCallsVerifyOnceInsideTheWindow() {
        val body = "a=1&b=2".toByteArray()
        val h = PeerAuth.header(secret, "aaaa", "POST", "/api/cluster/sync?x=1", body, 100_000, rnd)
        val nonces = NonceCache()
        assertEquals(PeerAuth.Check.Ok("aaaa"), PeerAuth.verify(listOf(secret), h, "POST", "/api/cluster/sync?x=1", body, 110_000, nonces))
        assertEquals(PeerAuth.Check.Bad("replayed request"), PeerAuth.verify(listOf(secret), h, "POST", "/api/cluster/sync?x=1", body, 110_000, nonces))
        assertIs<PeerAuth.Check.Bad>(PeerAuth.verify(listOf(secret), h, "POST", "/api/cluster/sync?x=1", body, 100_000 + PeerAuth.WINDOW_MS + 1, NonceCache()))
        assertIs<PeerAuth.Check.Bad>(PeerAuth.verify(listOf(secret), h, "POST", "/api/cluster/sync?x=2", body, 100_000, NonceCache()))
        assertIs<PeerAuth.Check.Bad>(PeerAuth.verify(listOf(secret), h, "POST", "/api/cluster/sync?x=1", "a=1".toByteArray(), 100_000, NonceCache()))
        assertIs<PeerAuth.Check.Bad>(PeerAuth.verify(listOf(Identity.newSecret(rnd)), h, "POST", "/api/cluster/sync?x=1", body, 100_000, NonceCache()))
        assertEquals(PeerAuth.Check.Bad("unsigned"), PeerAuth.verify(listOf(secret), null, "GET", "/", ByteArray(0), 0, NonceCache()))
    }

    @Test
    fun previousSecretWorksOnlyDuringTheGrace() {
        val id = Identity("0123456789abcdef", secret)
        val newer = id.rekey(Identity.newSecret(rnd), 1_000, graceMs = 500)
        val h = PeerAuth.header(secret, "aaaa", "GET", "/api/info", ByteArray(0), 1_200, rnd)
        assertIs<PeerAuth.Check.Ok>(PeerAuth.verify(newer.secrets(1_200), h, "GET", "/api/info", ByteArray(0), 1_200, NonceCache()))
        assertIs<PeerAuth.Check.Bad>(PeerAuth.verify(newer.secrets(1_600), h, "GET", "/api/info", ByteArray(0), 1_600, NonceCache()))
        assertEquals(newer, Identity.decode(newer.encode()))
    }

    @Test
    fun sessionsWorkOnEveryNodeUntilExpiryOrANewEpoch() {
        val s = Sessions.issue(secret, 3, 10_000, rnd)
        assertTrue(Sessions.valid(listOf(secret), s, 3, 9_999))
        assertFalse(Sessions.valid(listOf(secret), s, 3, 10_000))
        assertFalse(Sessions.valid(listOf(secret), s, 4, 5_000))
        assertFalse(Sessions.valid(listOf(Identity.newSecret(rnd)), s, 3, 5_000))
        assertFalse(Sessions.valid(listOf(secret), s.dropLast(1) + "0", 3, 5_000))
    }

    @Test
    fun joiningUnitsTakeTheFoundersSharedValuesAndKeepTheirTokens() {
        // Three units migrated with three different time zones (2026-10-12: they really differed).
        val founder = Node("c1a5e0000000c0de", 1_000)
        founder.put("set.tz", "Europe/Bucharest")
        founder.put("auth.token.f001", "1:hash1:ha")
        val joined = listOf("a1000000000000a1" to "America/Costa_Rica", "a3000000000000a3" to "Africa/Cairo").map { (id, tz) ->
            val n = Node(id, 2_000)
            n.put("set.tz", tz)
            n.put("auth.token.${id.take(4)}", "2:hash-$id:ha")
            n.put("auth.pin", "salt:hash")
            val r = Adopt.join(n.doc, founder.doc, Member(id, "Wall", 0, "10.0.0.1", 2_000), n.hlc)
            assertEquals(listOf("tz: $tz -> Europe/Bucharest", "pin: replaced by the cluster's (none)"), r.overwritten)
            founder.doc.mergeAll(r.doc.entries())
            r.doc
        }
        assertEquals("Europe/Bucharest", founder.doc.get("set.tz"))
        assertEquals(3, founder.doc.live("auth.token.").size)
        assertNull(founder.doc.get("auth.pin"))
        assertEquals(2, Member.all(founder.doc).size)
        assertTrue(joined.all { it.get("set.tz") == "Europe/Bucharest" })
    }

    @Test
    fun aSettingTheFounderNeverHadIsKeptNotReset() {
        // 2026-10-12 rollout: p1's older launcher had no `ambient`, p2/p3 had "normal".
        val founder = Node("aaaa", 1_000)
        founder.put("set.tz", "Europe/Bucharest")
        founder.put("set.idle", null) // a reset in the cluster still wins
        val n = Node("bbbb", 2_000)
        n.put("set.ambient", "normal")
        n.put("set.idle", "clock")
        val r = Adopt.join(n.doc, founder.doc, Member("bbbb", "B", 1, "", 0), n.hlc)
        assertEquals("normal", r.doc.get("set.ambient"))
        assertNull(r.doc.get("set.idle"))
        assertEquals(listOf("idle: clock -> (default)"), r.overwritten)
    }

    @Test
    fun aRevokedTokenStaysRevokedWhenItsUnitJoins() {
        val cluster = Node("aaaa", 1_000)
        cluster.put("auth.token.dead", null)
        val n = Node("bbbb", 2_000)
        n.put("auth.token.dead", "1:h:old")
        val r = Adopt.join(n.doc, cluster.doc, Member("bbbb", "B", 1, "", 0), n.hlc)
        assertNull(r.doc.get("auth.token.dead"))
    }

    @Test
    fun membersSortByWallAndRoundTrip() {
        val d = ConfigDoc()
        val h = Hlc { 5 }
        val m2 = Member("cccc", "Dreapta", 2, "10.0.0.3", 3, "v1")
        val m0 = Member("aaaa", "Stânga & co", 0, "10.0.0.1", 9)
        d.merge(Entry(Keys.member("cccc"), m2.encode(), h.next("x")))
        d.merge(Entry(Keys.member("aaaa"), m0.encode(), h.next("x")))
        assertEquals(listOf(m0, m2), Member.all(d))
        val b = Bundle.encode(Identity("0123456789abcdef", secret), d)
        val (id, doc) = Bundle.decode(b)!!
        assertEquals("0123456789abcdef", id.clusterId)
        assertEquals(d.digest(), doc.digest())
        assertNull(Bundle.decode("bundle short x\n"))
    }

    @Test
    fun credentialsRoundTripThroughTheDocument() {
        val c = Credentials(Random(1))
        c.setPin("1234")
        val (secretTok, t) = c.issue("Home Assistant", 77)
        val e = c.toEntries()
        val back = Credentials(Random(2))
        back.loadEntries(e["auth.pin"], e.filterKeys { it.startsWith("auth.token.") }
            .mapKeys { it.key.removePrefix("auth.token.") }.mapValues { it.value!! })
        assertTrue(back.checkPin("1234"))
        assertEquals(t.id, back.verify(secretTok)?.id)
        assertEquals("Home Assistant", back.list().single().name)
    }

    @Test
    fun membersCarryTheirRoomAndOlderEntriesDefaultToIt() {
        val d = ConfigDoc()
        val h = Hlc { 5 }
        val a = Member("aaaa", "Left", 0, "10.0.0.1", 9, "v1", "living-room")
        val b = Member("bbbb", "Right", 0, "10.0.0.2", 8, "v1", "bedroom")
        d.merge(Entry(Keys.member("aaaa"), a.encode(), h.next("x")))
        d.merge(Entry(Keys.member("bbbb"), b.encode(), h.next("x")))
        assertEquals(listOf(a), Member.inRoom(d, "living-room"))
        assertEquals(listOf(b), Member.inRoom(d, "bedroom"))
        // A pre-v3 entry (no `room`) belongs to the default room.
        val old = Member.decode("cccc", "name=Cee&wall=1&addr=10.0.0.3&joined=7")!!
        assertEquals(Keys.DEFAULT_ROOM, old.room)
        // Two rooms may both have a "wall 1": numbering is per room.
        assertEquals(0, a.wall)
        assertEquals(0, b.wall)
    }

    @Test
    fun roomsAreAnOrderedListOfValidIds() {
        val d = ConfigDoc()
        val h = Hlc { 5 }
        d.merge(Entry(Keys.ROOMS, Rooms.encode(listOf("living-room", "bedroom", "living-room", "Bad Id!")), h.next("x")))
        assertEquals(listOf("living-room", "bedroom"), Rooms.ids(d))
        assertEquals("living-room", Rooms.slug("Living Room"))
        assertEquals("room", Rooms.slug("  "))
        assertTrue(Rooms.valid("main"))
        assertFalse(Rooms.valid("Main"))
        assertFalse(Rooms.valid(""))
    }
}
