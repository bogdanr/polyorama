package io.github.bogdanr.polyorama.core.learn.hack

/*
 * Agentul T (plan 2026-12-12-polyorama-hacker-v1): a hacker mode of Tastez where the room is the network. Owner
 * 2026-12-12: "camera voastră este rețeaua pe care o spargi" (approved as "Spor la treabă!"). The projectors are real
 * networked computers; Umbra "took" the room, the agent takes it back wall by wall with real commands (ls, cat, ping,
 * ssh) whose effects happen on the walls. Pure Kotlin, host-tested; the agent draws it and does the network.
 */

/** A wall of the room as a machine: [wall] its 0-based number, [unit] its unit id; its name is `perete-<wall+1>`. */
data class Machine(val wall: Int, val unit: String) {
    val name: String get() = "perete-${wall + 1}"
}

/**
 * The words the mission's wall sends the others (`POST /api/learn/hack/wall?do=<word>&from=<unit>…`): one definition
 * for sender and receiver (AGENTS: a word built at run time is kept in core).
 */
enum class HackWire(val word: String) {
    /** Umbra holds this wall: red static and her message. `accent` = the agent's colour index. */
    OPEN("open"),
    /** Its name lit for a moment (it was listed). */
    NAME("name"),
    /** A ping arrives here (`ms` = the real round trip). */
    PULSE("pulse"),
    /** The agent is logged in here: `text` = the session's last lines (`\n` between them). */
    SHELL("shell"),
    /** ACCES PERMIS: the wall is the agent's now. `name` = the agent's first name (shown, never spoken). */
    FREED("freed"),
    /** The mission is over: back to what the wall showed before. */
    END("end"),
    /** Still here (every [HOLD_MS]): a wall not held for [LEASE_MS] lets go by itself (the mission's wall died). */
    HOLD("hold");

    companion object {
        fun of(w: String?) = entries.firstOrNull { it.word == w }
        const val HOLD_MS = 20_000L
        const val LEASE_MS = 75_000L
    }
}

/** What a command did besides printing (the wall acts on it). */
sealed class Effect {
    /** Each machine listed lights its name, one after another. */
    data class Listed(val machines: List<Machine>) : Effect()
    data class Ping(val m: Machine) : Effect()
    /** `ssh` asked for the password of [m]. */
    data class Login(val m: Machine) : Effect()
    /** The right password: the agent is in [m] (ACCES PERMIS). */
    data class In(val m: Machine) : Effect()
    object Exit : Effect()
    object Clear : Effect()
}

/** A command's answer: lines to print ([ok] = it worked) and what it did. */
data class Out(val lines: List<String>, val ok: Boolean = true, val effect: Effect? = null)

/**
 * A small Unix-like shell over the mission's files and the room's machines. Real command names and real behaviour
 * (paths, `..`, "No such file"), the messages in Romanian. A password prompt is a mode ([asking]): the next line is
 * the password, never echoed.
 */
class HackShell(val home: String, val machines: List<Machine>, private val files: Map<String, String>, private val passwords: Map<String, String>) {
    var host: String = home
        private set
    var cwd: String = "/home/agent"
        private set
    /** Waiting for the password of this machine (`ssh`). */
    var asking: Machine? = null
        private set
    /** Machines the agent got into. */
    val owned = LinkedHashSet<String>()
    val history = ArrayList<String>()

    val prompt: String get() = if (asking != null) "parola pentru ${asking!!.name}: " else "agent@$host:${short(cwd)}$ "

    private fun short(p: String) = if (p == "/home/agent") "~" else if (p.startsWith("/home/agent/")) "~/" + p.removePrefix("/home/agent/") else p

    fun machine(name: String): Machine? = machines.firstOrNull { it.name == name }

    /** Files of this host: keys `<host>:<absolute path>`; a directory is any prefix of a file's path. */
    private fun abs(p: String): String {
        val parts = ArrayList<String>()
        val start = when {
            p.startsWith("/") -> ""
            p == "~" || p.startsWith("~/") -> "/home/agent"
            else -> cwd
        }
        for (seg in (start + "/" + p.removePrefix("~")).split('/')) when (seg) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += seg
        }
        return "/" + parts.joinToString("/")
    }

    private fun fileAt(path: String): String? = files["$host:$path"]
    private fun isDir(path: String): Boolean = path == "/" || files.keys.any { it.startsWith("$host:$path/") }

    private fun children(dir: String): List<String> {
        val pre = "$host:" + (if (dir == "/") "/" else "$dir/")
        return files.keys.filter { it.startsWith(pre) }.map { it.removePrefix(pre).substringBefore('/') + if (it.removePrefix(pre).contains('/')) "/" else "" }
            .distinct().sorted()
    }

    fun run(line: String): Out {
        asking?.let { m ->
            asking = null
            return if (passwords[m.name] == line.trim()) {
                owned += m.name; host = m.name; cwd = "/home/agent"
                Out(listOf("Bun venit pe ${m.name}!"), effect = Effect.In(m))
            } else Out(listOf("Parolă greșită. Acces refuzat."), ok = false)
        }
        val t = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (t.isEmpty()) return Out(emptyList())
        history += line.trim()
        val arg = t.getOrNull(1)
        return when (t[0]) {
            "ls" -> {
                val p = abs(arg ?: ".")
                when {
                    fileAt(p) != null -> Out(listOf(arg!!))
                    isDir(p) -> Out(listOf(children(p).joinToString("   ")))
                    else -> Out(listOf("ls: ${arg}: nu există"), ok = false)
                }
            }
            "cd" -> {
                val p = abs(arg ?: "~")
                if (isDir(p)) { cwd = p; Out(emptyList()) } else Out(listOf("cd: ${arg}: nu e un dosar"), ok = false)
            }
            "pwd" -> Out(listOf(cwd))
            "cat" -> {
                if (arg == null) return Out(listOf("cat: ce fișier?"), ok = false)
                val p = abs(arg)
                val f = fileAt(p) ?: return Out(listOf(if (isDir(p)) "cat: $arg: e un dosar" else "cat: $arg: nu există"), ok = false)
                val lines = f.split('\n')
                Out(lines, effect = if (p.endsWith("/retea.txt")) Effect.Listed(machines.filter { m -> lines.any { it.startsWith(m.name) } }) else null)
            }
            "ping" -> {
                val m = arg?.let(::machine) ?: return Out(listOf("ping: ${arg ?: "?"}: calculator necunoscut"), ok = false)
                Out(emptyList(), effect = Effect.Ping(m))
            }
            "ssh" -> {
                val m = arg?.removePrefix("agent@")?.let(::machine) ?: return Out(listOf("ssh: ${arg ?: "?"}: calculator necunoscut"), ok = false)
                if (m.name == host) return Out(listOf("Ești deja pe ${m.name}."))
                if (m.name in owned) { host = m.name; cwd = "/home/agent"; return Out(listOf("Bun venit înapoi pe ${m.name}!"), effect = Effect.In(m)) }
                asking = m
                Out(emptyList(), effect = Effect.Login(m))
            }
            "exit" -> if (host == home) Out(listOf("Ești pe calculatorul tău.")) else { val was = host; host = home; cwd = "/home/agent"; Out(listOf("Ai ieșit de pe $was."), effect = Effect.Exit) }
            "whoami" -> Out(listOf("agent"))
            "clear" -> Out(emptyList(), effect = Effect.Clear)
            "history" -> Out(history.mapIndexed { i, h -> "${i + 1}  $h" })
            "help" -> Out(listOf("ls  cd  cat  pwd  ping  ssh  exit  whoami  history  clear"))
            else -> Out(listOf("${t[0]}: comandă necunoscută"), ok = false)
        }
    }
}

/**
 * A mission step: what the centre asks ([goal], spoken), the command that does it ([command]; guided mode types
 * exactly this), the card shown the first time a command is met ([cmd] = [meaning]), and when it is done ([done]).
 */
data class Step(
    val goal: String,
    val command: String,
    val cmd: String = "",
    val meaning: String = "",
    /** Is the step done after [out] in [sh]? */
    val done: (HackShell, Out) -> Boolean,
)

/** One mission over this room's machines: its title, its files, the steps. */
class Mission(val id: String, val title: String, val intro: String, val shell: HackShell, val target: Machine, val steps: List<Step>, val outro: String)

object Missions {
    /** Passwords the centre can find (lowercase: Shift comes later on the ladder). */
    private val WORDS = listOf("lumina", "fulger", "cometa", "racheta", "laser", "planeta", "vulcan", "zmeu")

    /**
     * Misiunea 1, "Camera e a mea" (owner's walk-through 2026-12-12): from the agent's own wall [home], find the room's
     * machines in a file, ping the [target] wall, read the clue, `ssh` into it with the password: ACCES PERMIS.
     */
    fun first(home: Machine, others: List<Machine>, target: Machine, seed: Int): Mission {
        val pw = WORDS[Math.floorMod(seed, WORDS.size)]
        val all = (listOf(home) + others).sortedBy { it.wall }
        val h = home.name
        val files = mapOf(
            "$h:/home/agent/retea.txt" to all.joinToString("\n") { m -> m.name + if (m == home) "   (tu)" else "   blocat de Umbra" },
            "$h:/home/agent/indiciu.txt" to "Umbra a încuiat ${target.name} cu parola: $pw",
            "$h:/home/agent/misiuni/1.txt" to "Eliberează un perete.",
        ) + all.filter { it != home }.associate { m -> "${m.name}:/home/agent/umbra.txt" to "Pe aici a fost Umbra." }
        val sh = HackShell(h, all, files, all.filter { it != home }.associate { it.name to pw })
        return Mission("m1", "Camera e a mea", "Umbra a preluat camera. Hai s-o luăm înapoi, perete cu perete.", sh, target, listOf(
            Step("Vezi ce e în dosarul tău.", "ls", "ls", "listează: arată ce e într-un dosar") { _, o -> o.ok },
            Step("Citește fișierul retea.txt: acolo sunt calculatoarele din cameră.", "cat retea.txt", "cat", "citește un fișier") { _, o -> o.effect is Effect.Listed },
            Step("Verifică dacă ${target.name} răspunde.", "ping ${target.name}", "ping", "verifică dacă un calculator răspunde") { _, o -> (o.effect as? Effect.Ping)?.m == target },
            Step("Citește indiciul.", "cat indiciu.txt") { _, o -> o.ok && o.lines.any { it.contains(pw) } },
            Step("Intră pe ${target.name}.", "ssh ${target.name}", "ssh", "intri într-un alt calculator, prin rețea") { sh2, _ -> sh2.asking == target },
            Step("Scrie parola.", pw) { _, o -> (o.effect as? Effect.In)?.m == target },
        ), "Ai eliberat ${target.name}!")
    }
}
