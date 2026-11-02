package io.github.bogdanr.polyorama.core.instrument

/** A surface owns its part and held notes; changing focus cannot redirect an eventual note-off. */
class Surface(val id: String, var part: Int = 0) {
    var label = ""
    var command = false
    var triggerA = 36
    var triggerB = 84
    var triggerSince = -1L
    var triggerLatched = false
    var learnTrigger = false
    val learnedTrigger = ArrayList<Int>(2)
    val held = HashMap<Int, Pair<Int, Int>>()
    val down = HashSet<Int>()
    val controls = HashMap<Int, Parameter>()
    val pots = HashMap<Int, Pickup>()
    var sustain = false
    val sustained = HashSet<Int>()
    var seenMs = 0L
    var page = 0
    var takeIndex = 0
    var parameter = Parameter.CUTOFF

    fun updateTrigger(now: Long): Boolean {
        if (triggerA in down && triggerB in down) {
            if (triggerSince < 0) triggerSince = now
            if (!command && now - triggerSince >= 500) { command=true;triggerLatched=true;return true }
        } else {
            triggerSince=-1;triggerLatched=false
            if(command) { command=false;return true }
        }
        return false
    }

}

/** Dwell selection is cancellable and fires once until the hand leaves the target. */
class Dwell(private val durationMs: Long = 1200) {
    var target = -1; private set
    var sinceMs = 0L; private set
    var progress = 0.0; private set
    private var fired = false
    fun update(hit: Int, now: Long): Int? {
        if (hit != target) { target = hit; sinceMs = now; fired = false }
        progress = if (hit < 0) 0.0 else ((now - sinceMs).toDouble() / durationMs).coerceIn(0.0, 1.0)
        if (hit >= 0 && progress >= 1 && !fired) { fired = true; return hit }
        return null
    }
}
