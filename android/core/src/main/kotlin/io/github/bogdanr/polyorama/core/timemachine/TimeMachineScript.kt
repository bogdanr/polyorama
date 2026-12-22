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

    /** Worlds that are a mystery (plan v2): nobody says where we are or what to look at, and no facts come up. */
    val MYSTERIES = setOf(TimeMachine.Era.DINOSAURS)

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

    /** What the narrator says when the world has come out of the light: where we are and what to look for. */
    fun arrival(era: TimeMachine.Era, lang: String): String = if (ro(lang)) when (era) {
        TimeMachine.Era.DINOSAURS -> "Am ajuns! Bine ați venit în lumea dinozaurilor. Priviți spre lac: o turmă de sauropozi cu gâtul lung. Și fiți cu ochii în patru, pe aici trece și tiranozaurul."
        TimeMachine.Era.ICE -> "Am ajuns în epoca de gheață. Aici e iarnă tot anul, iar pe malul lacului merg mamuții lânoși, cu colții lor uriași."
        TimeMachine.Era.STONE -> "Am ajuns în epoca de piatră. La foc, bătrânul spune o poveste, iar lângă copii stă un lup îmblânzit, unul dintre primii câini. Priviți și stânca pictată, și satul pescarilor de pe malul celălalt."
        TimeMachine.Era.EGYPT -> "Am ajuns în Egiptul antic. Piramidele abia se construiesc, măgarii cu poveri se întorc acasă, iar pe Nil plutesc bărci cu pânze."
        TimeMachine.Era.CASTLE -> "Am ajuns în Evul Mediu. Sus, pe stâncă, e castelul, iar cavalerii pornesc la drum cu lăncile lor."
        TimeMachine.Era.INTERWAR -> "Am ajuns în anul o mie nouă sute treizeci, la București, căruia i se spunea Micul Paris. Pe bulevarde trec tramvaie și primele automobile, iar ferestrele se aprind una câte una."
        TimeMachine.Era.HOME -> "Am ajuns acasă, în zilele noastre: un oraș mare, cu turnuri de sticlă, metrou și mii de lumini. Bine ați revenit, călători prin timp!"
        TimeMachine.Era.FUTURE -> "Am ajuns în viitor. Orașul e numai lumini, navele zboară printre turnuri, iar pe cer se vede inelul din jurul Pământului."
        TimeMachine.Era.LAB -> "Bine ați venit în laboratorul mașinii timpului! Nimeni n-a construit încă o mașină a timpului adevărată, dar tot ce vedeți aici e știință adevărată. Haideți să vedem cum merge fiecare mecanism."
    } else when (era) {
        TimeMachine.Era.DINOSAURS -> "We have arrived! Welcome to the age of dinosaurs. Look across the lake: a herd of long-necked sauropods. And keep your eyes open, the tyrannosaur comes this way too."
        TimeMachine.Era.ICE -> "We have arrived in the ice age. It is winter all year here, and woolly mammoths walk along the lake with their great tusks."
        TimeMachine.Era.STONE -> "We have arrived in the Stone Age. By the fire an elder tells a story, and beside the children lies a tame wolf, one of the very first dogs. Look at the painted rock too, and at the fishermen's village across the lake."
        TimeMachine.Era.EGYPT -> "We have arrived in ancient Egypt. The pyramids are still being built, donkeys laden with goods are coming home, and sailing boats glide on the Nile."
        TimeMachine.Era.CASTLE -> "We have arrived in the Middle Ages. Up on the rock stands the castle, and the knights are riding out with their lances."
        TimeMachine.Era.INTERWAR -> "We have arrived in the year nineteen thirty, in Bucharest, which people called Little Paris. Trams and the first motor cars go along the boulevards, and the windows light up one by one."
        TimeMachine.Era.HOME -> "We are home, in our own time: a big city of glass towers, a metro and thousands of lights. Welcome back, time travellers!"
        TimeMachine.Era.FUTURE -> "We have arrived in the future. The city is all lights, craft fly between the towers, and the ring around the Earth crosses the sky."
        TimeMachine.Era.LAB -> "Welcome to the time machine's laboratory! Nobody has built a real time machine yet, but everything you see here is real science. Let us see how each mechanism works."
    }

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
        val there = if (to in MYSTERIES) emptyList() else listOf(Line(trip.arriveS + 1.4, arrival(to, lang), 8.0))
        if (trip.walk) return there
        if (trip.flying) return listOf(Line(0.2, reroute(to, lang), 1.5)) + there
        val out = ArrayList<Line>()
        out += Line(0.25, destination(to, lang), 1.2)
        for (k in 0 until TimeMachine.COUNT) out += Line(TimeMachine.ARM_S + k - 0.05, count(TimeMachine.COUNT - k, lang), 0.15)
        out += Line(TimeMachine.LAUNCH_S, go(lang), 0.3)
        // leaving a mystery: one true thing about it, once it can no longer be seen
        if (TimeMachine.ERAS[trip.from] in MYSTERIES) out += Line(TimeMachine.LAUNCH_S + 2.6, "", 2.0, "truth")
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
        TimeMachine.ERAS.flatMap { listOfNotNull(destination(it, lang), if (it in MYSTERIES) null else arrival(it, lang)) } + TimeMachine.ERAS.map { reroute(it, lang) } +
        slow(lang) + WAYPOINTS.map { if (ro(lang)) it.ro else it.en } + TimeMachineFacts.all(lang)
}
