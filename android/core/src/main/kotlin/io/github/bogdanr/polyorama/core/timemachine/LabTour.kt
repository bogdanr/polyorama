package io.github.bogdanr.polyorama.core.timemachine

import kotlin.math.floor

/**
 * The laboratory's guided tour (owner 2026-12-01: "ne uităm la diferite mecanisme care sunt folosite
 * în funcționarea ei. Mecanismele trebuie să fie ancorate în realitate și să fie explicate clar
 * concepte pe care copiii de 10 ani să le înțeleagă bine"). Nobody has built a time machine, so the
 * laboratory shows the real science of time instead: how time is measured, where a machine's power
 * comes from, how time really does stretch, how we know how old a thing is, how a machine knows
 * which way it points.
 *
 * Five stations round the room, each with a lesson in three steps. A step is one sentence, said by
 * the narrator and shown on the station's own wall, while the mechanism **does** what the sentence
 * says (the pendulum is shortened and beats faster) and a lamp picks the station out. The stations
 * take turns; the scene's `mechanism` setting keeps the tour at one of them.
 *
 * The tour's clock (the **cue**) is seconds since the tour began, the same on every wall: a pure
 * function of the trip, so the walls, the mechanisms and the narrator agree without messages.
 */
object LabTour {
    /** A station: where round the room it stands (0..1, like a world's landmark), and its name. */
    enum class Station(val key: String, val at: Double, val ro: String, val en: String) {
        CLOCK("clock", 0.333, "Ceasornicul", "The clockwork"),
        POWER("power", 0.667, "Generatorul", "The generator"),
        ATOMIC("atomic", 0.167, "Ceasul atomic", "The atomic clock"),
        DATING("dating", 0.833, "Vârsta lucrurilor", "How old is it?"),
        GYRO("gyro", 0.0, "Giroscopul", "The gyroscope");

        fun title(lang: String) = if (lang == "ro") ro else en
    }

    val STATIONS = Station.values().toList()
    /** The `mechanism` setting's options: the tour, or one station. */
    val KEYS = listOf("auto") + STATIONS.map { it.key }
    const val MECHANISM = "mechanism"
    /** Where the machine itself stands: ahead. */
    const val MACHINE_AT = 0.5
    /** [place]'s name for the machine (the stations are 0 until [STATIONS].size). */
    const val MACHINE = 5

    /**
     * Where [item] (a station's ordinal, or [MACHINE]) stands in a room whose strip is [walls]
     * pictures long, 0..1 round it. A bench must not stand across the corner between two walls, so
     * when the strip is a whole number of pictures each gets the middle of one: the machine the
     * picture ahead (the one that begins at the strip's middle when the pictures are even in
     * number), the benches the others in their order round the room; in a room of four or five
     * walls some walls take two benches side by side. In a room of one to three pictures every
     * wall has two places: the machine takes one, and the benches share the rest, so in a room too
     * small for them all only those whose turn is nearest are there ([shown]). With pictures of
     * odd widths they stand evenly round the room ([Station.at]).
     */
    fun place(item: Int, walls: Double): Double {
        val even = if (item == MACHINE) MACHINE_AT else STATIONS[item].at
        val n = Math.round(walls).toInt()
        if (n < 1 || kotlin.math.abs(walls - n) > 0.02) return even
        val mw = n / 2
        if (n < 4) {
            // the machine at the right of the strip's middle's picture... its left place when there is a wall to its left
            val first = mw + (if (n == 1) 0.74 else 0.26)
            if (item == MACHINE) return first / n
            val k = RIGHTWARDS.indexOf(item) % benchSlots(n)
            // the places after the machine's, going right round the room, half a wall apart
            val p = first + 0.48 * (k + 1) + 0.04 * ((k + (if (n == 1) 2 else 1)) / 2)
            return (p - n * floor(p / n)) / n
        }
        if (item == MACHINE) return (mw + 0.5) / n
        // the benches as they come going right from the machine, round the room and back to its left
        val j = RIGHTWARDS.indexOf(item)
        val others = n - 1
        val slots = ArrayList<Double>()
        if (others >= STATIONS.size) {
            for (k in STATIONS.indices) slots += Math.floorMod(mw + 1 + floor((k + 0.5) * others / STATIONS.size).toInt(), n) + 0.5
        } else {
            // four or five walls: the walls beside the machine's (four) or the one after it (five) take two benches
            for (k in 0 until others) {
                val wall = Math.floorMod(mw + 1 + k, n)
                val two = if (others == 3) k != 1 else k == 1
                if (two) { slots += wall + 0.26; slots += wall + 0.74 } else slots += wall + 0.5
            }
        }
        return slots[j] / n
    }

    /** The places for benches in a room of [n] pictures too small for one each: two a wall, less the machine's. */
    private fun benchSlots(n: Int) = minOf(STATIONS.size, 2 * n - 1)

    /**
     * How much of [item] is there at [cue] in a room [walls] pictures long, 0..1. In a room with a
     * place for every bench, all of it, always. In a smaller one several benches share a place: the
     * one whose turn it is, or comes soonest, stands there; it goes as its turn ends and the next
     * comes as its own begins, each over a couple of seconds.
     */
    fun shown(item: Int, walls: Double, cue: Double): Double {
        val n = Math.round(walls).toInt()
        if (item == MACHINE || n >= 4 || n < 1 || kotlin.math.abs(walls - n) > 0.02) return 1.0
        val m = benchSlots(n)
        if (m >= STATIONS.size) return 1.0
        val slot = RIGHTWARDS.indexOf(item) % m
        // of the benches that share this place, the one whose turn is now or next
        fun holder(now: Int): Int = STATIONS.indices.filter { RIGHTWARDS.indexOf(it) % m == slot }.minByOrNull { Math.floorMod(it - now, STATIONS.size) }!!
        // before the tour: the bench that will be first is already there
        val s = at(cue) ?: return if (holder(if (cue <= -WAITS) floor(-cue / WAITS).toInt() - 1 else 0) == item) 1.0 else 0.0
        if (holder(s.station) != item) return 0.0
        // (it was there before the tour began; and a tour kept at one station never sends its bench away)
        if (cue >= KEPT || cue < STATION_S && holder(0) == item && s.station == 0) return if (cue >= KEPT) 1.0 else
            (if (holder(1) != item) 1 - ramp(s.local, STATION_S - 2.2, STATION_S - 0.3) else 1.0)
        val came = if (holder(Math.floorMod(s.station - 1, STATIONS.size)) != item) ramp(s.local, 0.2, 2.0) else 1.0
        val goes = if (holder(Math.floorMod(s.station + 1, STATIONS.size)) != item) 1 - ramp(s.local, STATION_S - 2.2, STATION_S - 0.3) else 1.0
        return came * goes
    }

    private val RIGHTWARDS by lazy { listOf(Station.POWER, Station.DATING, Station.GYRO, Station.ATOMIC, Station.CLOCK).map { it.ordinal } }

    /** The lamp finds the station; then three steps of [STEP_S]; then a rest before the next station. */
    const val INTRO_S = 3.0
    const val STEP_S = 15.0
    const val STEPS = 3
    const val REST_S = 6.0
    const val STATION_S = INTRO_S + STEPS * STEP_S + REST_S
    /** A step's words are up for this long of its [STEP_S]. */
    const val SHOWN_S = 13.5
    /** The tour begins this long after the arrival (the title and the narrator's welcome first). */
    const val FIRST_S = 26.0

    private fun f(ro: String, en: String) = TimeMachineFacts.Fact(ro, en)

    /** The lessons, [STEPS] sentences per station, in the stations' order. Every number in them is the real one. */
    val LESSONS: List<TimeMachineFacts.Fact> = listOf(
        // the clockwork: how time is measured
        f("Un pendul bate mereu în același ritm, fie că se leagănă larg sau doar puțin. De aceea e bun de ceas.",
            "A pendulum keeps the same beat whether it swings wide or just a little. That is why it makes a good clock."),
        f("Scurtează pendulul și bate mai repede. Cel de un metru face un dus-întors în două secunde, cel scurt într-una.",
            "Shorten a pendulum and it beats faster. The one-metre one swings there and back in two seconds, the short one in one."),
        f("Ancora lasă roata să treacă dinte cu dinte: tic, tac. Roata mică se învârte de șase ori la o tură a celei mari.",
            "The anchor lets the wheel pass one tooth at a time: tick, tock. The small gear turns six times for one turn of the big one."),
        // the generator: where the power comes from
        f("Când un magnet se mișcă lângă o bobină de sârmă, prin sârmă pornește curent electric. A descoperit-o Faraday, în 1831.",
            "When a magnet moves near a coil of wire, electric current starts to flow in the wire. Faraday discovered it in 1831."),
        f("Cu cât magnetul se învârte mai repede, cu atât becul luminează mai tare. Așa merg dinamul bicicletei și centralele.",
            "The faster the magnet spins, the brighter the bulb. That is how a bicycle dynamo and a power station work."),
        f("Volantul e o roată grea: odată pornită, se tot învârte. Ține minte mișcarea și o dă înapoi când e nevoie.",
            "A flywheel is a heavy wheel: once it spins, it keeps spinning. It stores the motion and gives it back when needed."),
        // the atomic clock and Einstein: time really stretches
        f("Cel mai precis ceas numără bătăile atomului de cesiu: peste nouă miliarde într-o singură secundă.",
            "The most precise clock counts the beats of the caesium atom: more than nine billion in a single second."),
        f("Lumina merge mereu la fel de repede. În ceasul care se mișcă are drum mai lung, deci ticăie mai rar. A arătat-o Einstein.",
            "Light always travels at the same speed. In the moving clock it has farther to go, so it ticks slower. Einstein showed it."),
        f("E adevărat: ceasurile de pe sateliții GPS o iau înainte cu 38 de milionimi de secundă pe zi și sunt corectate.",
            "It is real: the clocks on GPS satellites run ahead by 38 millionths of a second a day and must be corrected."),
        // dating: how we know how old a thing is
        f("În fiecare an copacul mai adaugă un inel. Numeri inelele și afli câți ani are.",
            "Every year a tree adds one more ring. Count the rings and you know how old it is."),
        f("Carbonul 14 din oase și lemn se înjumătățește la fiecare 5 730 de ani. Așa aflăm vârsta picturilor din peșteri.",
            "The carbon-14 in bones and wood halves every 5,730 years. That is how we date the paintings in the caves."),
        f("Lumina Soarelui face opt minute până la noi. Când privești stelele, vezi trecutul: lumina lor a plecat demult.",
            "Sunlight takes eight minutes to reach us. When you look at the stars you see the past: their light left long ago."),
        // the gyroscope: which way the machine points
        f("O roată care se învârte repede își ține direcția, oricum ai întoarce suportul. Se numește giroscop.",
            "A wheel that spins fast keeps pointing the same way, however you turn its frame. It is called a gyroscope."),
        f("Când roata se oprește, nu o mai ține nimic: se înclină odată cu suportul.",
            "When the wheel stops, nothing holds it any more: it tilts along with its frame."),
        f("Telefonul tău are un giroscop minuscul. Avioanele și navele spațiale au unele mari, ca să știe încotro sunt întoarse.",
            "Your phone has a tiny gyroscope. Aeroplanes and spacecraft carry big ones, to know which way they are turned."),
    )

    fun lesson(station: Int, step: Int) = LESSONS[station * STEPS + step]

    /** Where the tour is: which station, which step (-1 = the lamp is finding it, or it rests), seconds into the step and into the station. */
    class State(val station: Int, val step: Int, val u: Double, val local: Double)

    /** The tour's clock from seconds since it began ([tour], negative before): all stations in turn, or only [mechanism] - 1. */
    fun cue(mechanism: Int, tour: Double): Double = when {
        mechanism <= 0 || mechanism > STATIONS.size -> tour
        // kept at one station: its turn over and over, told apart from the tour by [KEPT] (before it begins: by which station waits)
        tour < 0 -> tour - mechanism * WAITS
        else -> KEPT + (mechanism - 1) * STATION_S + tour % STATION_S
    }

    /** A cue from here on is of a tour kept at one station (a whole number of rounds, so [at] reads it as any other). */
    private const val KEPT = 1000 * 5 * STATION_S
    private const val WAITS = 1e6

    /** The tour at [cue]; null before it begins. */
    fun at(cue: Double): State? {
        if (cue < 0 || cue.isNaN()) return null
        val k = floor(cue / STATION_S)
        val local = cue - k * STATION_S
        val station = Math.floorMod(k.toLong(), STATIONS.size.toLong()).toInt()
        val inSteps = local - INTRO_S
        val step = if (inSteps < 0 || inSteps >= STEPS * STEP_S) -1 else floor(inSteps / STEP_S).toInt()
        return State(station, step, if (step < 0) 0.0 else inSteps - step * STEP_S, local)
    }

    private fun ramp(x: Double, a: Double, b: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }

    /** How much [station]'s lamp is on it at [cue], 0..1: it comes up as the station's turn begins and goes down as it rests. */
    fun lit(cue: Double, station: Int): Double {
        val s = at(cue) ?: return 0.0
        if (s.station != station) return 0.0
        return ramp(s.local, 0.2, 2.2) * (1 - ramp(s.local, STATION_S - 3.5, STATION_S - 0.5))
    }

    /** Seconds into [step] of [station] at [cue], or -1 when that step is not the one being shown. */
    fun step(cue: Double, station: Int, step: Int): Double {
        val s = at(cue) ?: return -1.0
        return if (s.station == station && s.step == step) s.u else -1.0
    }

    /** Seconds since [station]'s first step began (through its later steps and its rest), or -1 when it is not its turn. */
    fun since(cue: Double, station: Int): Double {
        val s = at(cue) ?: return -1.0
        return if (s.station == station && s.local >= INTRO_S) s.local - INTRO_S else -1.0
    }

    /**
     * The steps shown between [fromS] and [toS] seconds into [trip] (which arrived in the laboratory):
     * what [TimeMachineFacts.between] gives for this world.
     */
    fun between(trip: TimeMachine.Trip, mechanism: Int, fromS: Double, toS: Double): List<TimeMachineFacts.Shown> {
        val start = trip.arriveS + FIRST_S
        if (toS < start) return emptyList()
        val one = mechanism in 1..STATIONS.size
        val out = ArrayList<TimeMachineFacts.Shown>()
        var k = maxOf(0L, floor((fromS - start) / STATION_S).toLong() - 1)
        while (true) {
            val t0 = start + k * STATION_S
            if (t0 > toS) break
            val station = if (one) mechanism - 1 else Math.floorMod(k, STATIONS.size.toLong()).toInt()
            for (step in 0 until STEPS) {
                val at = t0 + INTRO_S + step * STEP_S
                if (at > toS || at + SHOWN_S <= fromS) continue
                out += TimeMachineFacts.Shown(lesson(station, step), at, SHOWN_S, k, station * STEPS + step, station)
            }
            k++
        }
        return out
    }
}
