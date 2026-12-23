package io.github.bogdanr.polyorama.core.timemachine

/**
 * What the time machine's narrator says on a trip, and when (plan time-machine v1; owner
 * 2026-11-27: "audio imersiv narat"). The walls have the lines spoken by fono, in its voice, and
 * keep the recordings; numbers are written as they are said. Romanian and English.
 */
object TimeMachineScript {
    /**
     * [text] starts [atS] seconds into the trip; if its recording comes late it may still start up to [lateS] after that.
     * [clip] = one of the narrator's own recordings (plan v2: `tools/timemachine/lines/`) instead of fono saying [text].
     */
    class Line(val atS: Double, val text: String, val lateS: Double, val clip: String = "") {
        val lenS: Double get() = if (clip.isEmpty()) duration(text) else CLIP_S
    }

    /** The longest a recorded line takes. */
    const val CLIP_S = 6.0

    /** Worlds that are a mystery (plan v2, v3): nobody says where we are or what to look at; the narrator's few words come with what happens ([Prowl], `film/Mystery`). */
    val MYSTERIES = TimeMachine.Era.entries.toSet() - TimeMachine.Era.LAB

    private fun ro(lang: String) = lang == "ro"

    /** "Destination: …" with how long ago, as it is said aloud. */
    fun destination(era: TimeMachine.Era, lang: String): String = if (ro(lang)) when (era) {
        TimeMachine.Era.DINOSAURS -> "Destinația: lumea dinozaurilor. Acum șaizeci și șase de milioane de ani."
        TimeMachine.Era.ICE -> "Destinația: epoca de gheață. Acum douăzeci de mii de ani."
        TimeMachine.Era.STONE -> "Destinația: epoca de piatră. Acum zece mii de ani."
        TimeMachine.Era.EGYPT -> "Destinația: Egiptul antic. Acum patru mii cinci sute de ani."
        TimeMachine.Era.CASTLE -> "Destinația: Evul Mediu. Anul o mie trei sute cincizeci."
        TimeMachine.Era.INTERWAR -> "Destinația: perioada interbelică. Bucureștiul anului o mie nouă sute treizeci."
        TimeMachine.Era.HOME -> "Destinația: acasă. Ne întoarcem în zilele noastre."
        TimeMachine.Era.FUTURE -> "Destinația: viitorul. Anul două mii o sută cincizeci."
        TimeMachine.Era.LAB -> "Destinația: laboratorul. Ne întoarcem în atelierul mașinii timpului."
    } else when (era) {
        TimeMachine.Era.DINOSAURS -> "Destination: the age of dinosaurs. Sixty-six million years ago."
        TimeMachine.Era.ICE -> "Destination: the ice age. Twenty thousand years ago."
        TimeMachine.Era.STONE -> "Destination: the Stone Age. Ten thousand years ago."
        TimeMachine.Era.EGYPT -> "Destination: ancient Egypt. Four thousand five hundred years ago."
        TimeMachine.Era.CASTLE -> "Destination: the Middle Ages. The year thirteen fifty."
        TimeMachine.Era.INTERWAR -> "Destination: between the wars. Bucharest in the year nineteen thirty."
        TimeMachine.Era.HOME -> "Destination: home. We are going back to our own time."
        TimeMachine.Era.FUTURE -> "Destination: the future. The year twenty-one fifty."
        TimeMachine.Era.LAB -> "Destination: the laboratory. We are going back to the time machine's workshop."
    }

    /** What the narrator says when the laboratory has come out of the light. */
    fun arrival(lang: String): String =
        if (ro(lang)) "Bine ați venit în laboratorul mașinii timpului! Nimeni n-a construit încă o mașină a timpului adevărată, dar tot ce vedeți aici e știință adevărată. Haideți să vedem cum merge fiecare mecanism."
        else "Welcome to the time machine's laboratory! Nobody has built a real time machine yet, but everything you see here is real science. Let us see how each mechanism works."

    fun count(n: Int, lang: String): String = if (ro(lang)) listOf("Unu!", "Doi!", "Trei!")[n - 1] else listOf("One!", "Two!", "Three!")[n - 1]
    fun go(lang: String) = if (ro(lang)) "Pornim!" else "Here we go!"
    fun flight(past: Boolean, lang: String) = if (ro(lang)) {
        if (past) "Țineți-vă bine! Zburăm înapoi în timp." else "Țineți-vă bine! Zburăm înainte, spre viitor."
    } else if (past) "Hold on tight! We are flying back in time." else "Hold on tight! We are flying forward, into the future."
    fun reroute(era: TimeMachine.Era, lang: String) = (if (ro(lang)) "Schimbăm cursul. " else "Changing course. ") + destination(era, lang)
    fun welcome(lang: String) = if (ro(lang)) "Bun venit în laboratorul mașinii timpului. Priviți mecanismele, apoi alegeți o destinație și pornim."
        else "Welcome to the time machine's laboratory. Look at the mechanisms, then choose a destination and off we go."

    /**
     * What the long journey passes on its way (owner 2026-11-27: the long journey is minutes long):
     * the year, and what happened then, as it is said aloud. Spoken as its year goes by on the counter.
     */
    class Waypoint(val year: Int, val ro: String, val en: String)

    val WAYPOINTS = listOf(
        Waypoint(2100, "Anul două mii o sută. Începe un secol nou.", "The year twenty-one hundred. A brand new century begins."),
        Waypoint(2050, "Anul două mii cincizeci. Acum voi sunteți deja oameni mari.", "The year twenty fifty. By now you are all grown up."),
        Waypoint(1969, "O mie nouă sute șaizeci și nouă. Primii oameni pășesc pe Lună.", "Nineteen sixty-nine. The first people walk on the Moon."),
        Waypoint(1903, "O mie nouă sute trei. Frații Wright zboară cu primul avion.", "Nineteen oh three. The Wright brothers fly the first aeroplane."),
        Waypoint(1879, "O mie opt sute șaptezeci și nouă. Se aprinde primul bec.", "Eighteen seventy-nine. The first light bulb glows."),
        Waypoint(1492, "O mie patru sute nouăzeci și doi. Columb traversează oceanul spre America.", "Fourteen ninety-two. Columbus sails across the ocean to America."),
        Waypoint(1000, "Anul o mie. Vikingii navighează pe mări.", "The year one thousand. The Vikings sail the seas."),
        Waypoint(79, "Anul șaptezeci și nouă. Vulcanul Vezuviu acoperă orașul Pompei.", "The year seventy-nine. Mount Vesuvius buries the town of Pompeii."),
        Waypoint(-776, "Acum aproape trei mii de ani. Primele Jocuri Olimpice.", "Nearly three thousand years ago. The first Olympic Games."),
        Waypoint(-2560, "Acum patru mii cinci sute de ani. Se ridică marile piramide.", "Four and a half thousand years ago. The great pyramids are rising."),
        // (ten thousand years before today, as the counter shows it: the stone age is told in round thousands)
        Waypoint(-8000, "Acum zece mii de ani. Oamenii încep să cultive pământul.", "Ten thousand years ago. People begin to farm the land."),
    )

    /** At first the years go slowly: the long journey says so, then the counter shows it. */
    fun slow(lang: String) = if (ro(lang)) "La început anii trec încet, câte unul pe secundă. Priviți contorul: merge tot mai repede."
        else "At first the years go by slowly, one every second. Watch the counter: it goes faster and faster."

    /** About how long [text] takes to say (fono speaks ~15 characters a second). */
    fun duration(text: String): Double = 0.6 + text.length / 15.0

    /** The lines of [trip], in order; [nowYear] = the year on the wall's clock. */
    fun lines(trip: TimeMachine.Trip, lang: String, nowYear: Int = TimeMachine.thisYear()): List<Line> {
        val to = TimeMachine.ERAS[trip.to]
        if (trip.still) return listOf(Line(1.5, welcome(lang), 6.0))
        val there = if (to in MYSTERIES) emptyList() else listOf(Line(trip.arriveS + 1.4, arrival(lang), 8.0))
        if (trip.walk) return there
        if (trip.flying) return listOf(Line(0.2, reroute(to, lang), 1.5)) + there
        val out = ArrayList<Line>()
        out += Line(0.25, destination(to, lang), 1.2)
        for (k in 0 until TimeMachine.COUNT) out += Line(TimeMachine.ARM_S + k - 0.05, count(TimeMachine.COUNT - k, lang), 0.15)
        out += Line(TimeMachine.LAUNCH_S, go(lang), 0.3)
        // leaving a mystery: one true thing about it, once it can no longer be seen
        if (TimeMachine.ERAS[trip.from] in MYSTERIES) out += Line(TimeMachine.LAUNCH_S + 2.6, "", 2.0, io.github.bogdanr.polyorama.core.timemachine.film.Mystery.truth(TimeMachine.ERAS[trip.from]))
        else out += Line(TimeMachine.LAUNCH_S + 2.6, flight(trip.dir < 0, lang), 2.0)
        if (trip.long) {
            var free = out.last().let { it.atS + it.lenS } + 1.0
            val slowAt = maxOf(free, TimeMachine.LAUNCH_S + 9.0)
            out += Line(slowAt, slow(lang), 2.0)
            free = slowAt + duration(slow(lang)) + 1.0
            // the years passed on the way, each as the counter shows it, while there is time to say it
            val a0 = TimeMachine.ERAS[trip.from].ago(nowYear).toDouble()
            val a1 = to.ago(nowYear).toDouble()
            val passed = WAYPOINTS.map { it to (nowYear - it.year).toDouble() }
                .filter { (_, ago) -> ago > minOf(a0, a1) + 5 && ago < maxOf(a0, a1) - 5 }
                .map { (w, ago) -> w to TimeMachine.LAUNCH_S + TimeMachine.longWhen(ago, a0, a1, trip.flightS) }
                .sortedBy { it.second }
            for ((w, at) in passed) {
                val text = if (ro(lang)) w.ro else w.en
                if (at < free || at + duration(text) > trip.arriveS - 0.5) continue
                out += Line(at, text, 2.0)
                free = at + duration(text) + 0.8
            }
        }
        return out + there
    }

    /** Every line there is in [lang], the ones needed first first: for having them all recorded ahead. */
    fun all(lang: String): List<String> = (1..TimeMachine.COUNT).map { count(it, lang) } + go(lang) + flight(true, lang) + flight(false, lang) + welcome(lang) +
        TimeMachine.ERAS.flatMap { listOfNotNull(destination(it, lang), if (it in MYSTERIES) null else arrival(lang)) } + TimeMachine.ERAS.map { reroute(it, lang) } +
        slow(lang) + WAYPOINTS.map { if (ro(lang)) it.ro else it.en }
}
