package io.github.bogdanr.polyorama.core.cluster

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The information architecture (settings-ia plan v1): five categories chosen by intent, sections
 * inside them, no empty bucket. These tests are the guard rail for the phone, the web UI and the
 * wall's own Settings, which all render [SettingsRegistry] — a setting that lands in a category
 * nobody shows would silently disappear from every screen.
 */
class SettingsIaTest {
    private val C = SettingsRegistry.Category
    private val S = SettingsRegistry.Section

    @Test
    fun everyVisibleSettingHasAKnownCategoryAndSection() {
        for (d in SettingsRegistry.all) {
            if (d.hidden) continue
            assertTrue(d.category in C.all, "${d.key}: category '${d.category}' is not one of ${C.all}")
            val sections = S.order[d.category]
            assertTrue(sections != null, "${d.key}: category '${d.category}' has no section order")
            assertTrue(d.section in sections!!, "${d.key}: section '${d.section}' is not in $sections")
        }
    }

    @Test
    fun everyToolHasAKnownCategoryAndSection() {
        for (t in SettingsRegistry.tools) {
            assertTrue(t.category in C.all, "tool ${t.id}: category '${t.category}' is not one of ${C.all}")
            assertTrue(t.section in (S.order[t.category] ?: emptyList()),
                "tool ${t.id}: section '${t.section}' is not in ${S.order[t.category]}")
        }
    }

    @Test
    fun noEmptyCategoriesOrSections() {
        for (c in SettingsRegistry.categories()) {
            val sections = SettingsRegistry.sections(c)
            assertTrue(sections.isNotEmpty(), "category '$c' is shown but has no section")
            for (s in sections) assertTrue(SettingsRegistry.rows(c, s).isNotEmpty(), "$c/$s is empty")
        }
        // The reverse: nothing that has rows may be dropped from the display order.
        for (d in SettingsRegistry.all.filter { !it.hidden }) {
            assertTrue(d.section in SettingsRegistry.sections(d.category),
                "${d.key} is in ${d.category}/${d.section}, which is not shown")
        }
    }

    /**
     * The rule that killed `Clock`, `Light`, `Alarm` and `Photos` as categories: a category is only
     * worth its own screen when it covers at least three distinct goals. Two rows in one bucket is
     * a section, not a category.
     */
    @Test
    fun everyCategoryCoversAtLeastThreeGoals() {
        for (c in SettingsRegistry.categories()) {
            val rows = SettingsRegistry.sections(c).sumOf { SettingsRegistry.rows(c, it).size }
            assertTrue(rows >= 3, "category '$c' has only $rows rows; it should be a section of another category")
        }
    }

    @Test
    fun everyCategoryHasAtLeastOneSectionWithARealName() {
        assertEquals(C.all, SettingsRegistry.categories(), "all five categories should have rows")
        for (c in C.all) assertTrue(S.order[c]!!.isNotEmpty(), "no section order for $c")
    }

    @Test
    fun keysAreUnique() {
        val keys = SettingsRegistry.all.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "duplicate setting key: ${keys.groupBy { it }.filter { it.value.size > 1 }.keys}")
        val ids = SettingsRegistry.tools.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "duplicate tool id: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}")
    }

    /** Two rows at the same order in one section would render in an arbitrary order. */
    @Test
    fun orderIsUniqueInsideASection() {
        for (c in C.all) for (s in S.order[c]!!) {
            val orders = SettingsRegistry.rows(c, s).map {
                when (it) {
                    is SettingDef -> it.order
                    is ToolDef -> it.order
                    else -> error("unexpected row $it")
                }
            }
            assertEquals(orders.size, orders.toSet().size, "$c/$s has duplicate order values: $orders")
        }
    }

    /** The retired `group` stays for older clients and HA; it must not point at a missing bucket. */
    @Test
    fun legacyGroupStillResolves() {
        for (d in SettingsRegistry.all) assertTrue(d.group.isNotBlank(), "${d.key} has no legacy group")
    }

    /** The settings the phone's Now/Settings screens and HA rely on, so a rename can't drop one. */
    @Test
    fun criticalSettingsSurviveTheReorganisation() {
        val required = listOf(
            "cluster_name", "lang", "display", "menu_bar", "idle", "idle_min", "standby_idle_min",
            "presence_on", "light_edge", "light_boost", "lamp_sun_style", "lamp_moon_phase", "alarm_warn_c", "alarm_crit_c",
            "name", "wall", "power_on", "mirror", "pic_mode", "brightness", "contrast",
            "saturation", "hue", "sharpness", "color_temp", "kinect_presence", "kinect_interactive",
            "net_diag", "net_diag_corner", "tz", "ntp_host", "immich_url",
        )
        val keys = SettingsRegistry.all.map { it.key }.toSet()
        val missing = required.filter { it !in keys }
        assertTrue(missing.isEmpty(), "settings lost in the reorganisation: $missing")
    }

    /** A tool that acts on one wall must be marked so the client can use the sticky selector. */
    @Test
    fun unitToolsAreMarked() {
        val unitTools = SettingsRegistry.tools.filter { it.unit }.map { it.id }.toSet()
        assertEquals(setOf("identify", "apps", "keystone", "kinect_view", "calibrate"), unitTools)
    }

    /**
     * Connections (owner 2026-12-03) is what the room is connected to: devices, services, network.
     * Bluetooth is there and not under Projectors; the time zone is in System, not there.
     */
    @Test
    fun connectionsHoldsDevicesAndServicesAndNoClock() {
        assertEquals("Connections", C.label[C.CONNECTION])
        assertEquals(listOf(S.DEVICES, S.SERVERS, S.DROPS, S.DIAGNOSTICS), SettingsRegistry.sections(C.CONNECTION))
        assertEquals(C.CONNECTION, SettingsRegistry.tools.first { it.id == "bluetooth" }.category)
        assertTrue(S.DEVICES !in SettingsRegistry.sections(C.PROJECTORS))
        for (k in listOf("tz", "ntp_host")) {
            val d = SettingsRegistry.byKey(k)!!
            assertEquals(C.SYSTEM to S.TIME, d.category to d.section, k)
        }
        val servers = SettingsRegistry.rows(C.CONNECTION, S.SERVERS).map { (it as SettingDef).key }
        assertEquals(listOf("immich_url", "frigate_url", "fono_url"), servers, "one address per service, nothing else")
    }

    /** Keystone is one row (owner 2026-11-27): no Auto keystone switch, no "Correct" or "Off" rows beside it. */
    @Test
    fun keystoneIsOneRow() {
        val rows = SettingsRegistry.rows(SettingsRegistry.Category.PROJECTORS, SettingsRegistry.Section.POSITION)
        val ids = rows.map { (it as? SettingDef)?.key ?: (it as ToolDef).id }
        assertTrue("keystone" in ids && "auto_keystone" !in ids && "keystone_off" !in ids, "position rows: $ids")
        assertEquals("screen:keystone", SettingsRegistry.tools.first { it.id == "keystone" }.action)
    }

    /** Picture shows only its mode until "More" is opened; the trim is five volume steps either way. */
    @Test
    fun pictureFoldsAndTrimSteps() {
        val pic = SettingsRegistry.rows(SettingsRegistry.Category.PROJECTORS, SettingsRegistry.Section.PICTURE).filterIsInstance<SettingDef>()
        assertEquals(listOf("pic_mode"), pic.filter { !it.more }.map { it.key })
        val trim = SettingsRegistry.byKey("volume_trim")!!
        assertEquals(io.github.bogdanr.polyorama.core.remote.RoomVolume.STEP, trim.step)
        assertEquals(-5 * trim.step to 5 * trim.step, trim.min to trim.max)
    }

    @Test
    fun everyToolHasAnAction() {
        for (t in SettingsRegistry.tools) {
            assertTrue(t.action.startsWith("/api/") || t.action.startsWith("screen:"),
                "tool ${t.id}: action '${t.action}' is neither an API path nor a screen id")
        }
    }

    /**
     * The tree `GET /api/settings` serialises and every client renders. Pinned by id so a rename
     * shows up as a test failure instead of a silently empty screen on the phone.
     */
    @Test
    fun layoutHasTheFiveCategoriesInOrder() {
        assertEquals(listOf("room", "projectors", "cameras", "connection", "system"),
            SettingsRegistry.layout().map { it.id })
    }

    @Test
    fun layoutSectionsAndRowsAreWellFormed() {
        for (c in SettingsRegistry.layout()) {
            assertTrue(c.sections.isNotEmpty(), "${c.id}: no sections")
            for (s in c.sections) {
                assertTrue(s.id in (S.order[c.id] ?: emptyList()), "${c.id}/${s.id}: unknown section")
                assertTrue(s.rows.isNotEmpty(), "${c.id}/${s.id}: no rows")
                for (row in s.rows) {
                    when (row) {
                        is SettingDef -> {
                            assertEquals(c.id, row.category, "${row.key}: category mismatch in the tree")
                            assertEquals(s.id, row.section, "${row.key}: section mismatch in the tree")
                            assertTrue(!row.hidden, "${row.key}: a hidden setting reached the tree")
                        }
                        is ToolDef -> {
                            assertEquals(c.id, row.category, "${row.id}: category mismatch in the tree")
                            assertEquals(s.id, row.section, "${row.id}: section mismatch in the tree")
                        }
                        else -> error("unexpected row $row")
                    }
                }
            }
        }
    }

    /** Every visible setting must be reachable from the tree — that is what the clients render. */
    @Test
    fun everyVisibleSettingAppearsInTheTree() {
        val inTree = SettingsRegistry.layout()
            .flatMap { it.sections }.flatMap { it.rows }
            .filterIsInstance<SettingDef>().map { it.key }.toSet()
        val missing = SettingsRegistry.all.filter { !it.hidden }.map { it.key }.filter { it !in inTree }
        assertTrue(missing.isEmpty(), "settings not reachable from the tree: $missing")
        val tools = SettingsRegistry.layout().flatMap { it.sections }.flatMap { it.rows }
            .filterIsInstance<ToolDef>().map { it.id }.toSet()
        assertEquals(SettingsRegistry.tools.map { it.id }.toSet(), tools)
    }

    @Test
    fun everyVisibleSettingHasAShortTitle() {
        // Without one, the phone and the web showed the raw key (adult_presence_window).
        val missing = SettingsRegistry.all.filter { !it.hidden && it.key !in SettingsRegistry.title }.map { it.key }
        assertEquals(emptyList(), missing)
    }
}
