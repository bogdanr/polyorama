package io.github.bogdanr.polyorama.core.instrument

/** Shared USB/BLE behavior. An input retains its part until its eventual note-off, including sustain. */
class InstrumentControllers(
    private val selected:()->Int,
    private val value:(Int,Parameter)->Double,
    private val emit:(String,Map<String,String>)->Unit,
    private val clock:()->Long
) {
    private class Channel {
        val held=LinkedHashMap<Int,Int>()
        val sustained=HashSet<Int>()
        var sustain=false
    }
    private class Device(val id:String,var label:String) {
        var connected=true
        var fixed:Int?=null
        var seen=0L
        var learn:Parameter?=null
        var learnAction:String?=null
        var modifier:String?=null
        var shifted=false
        val shiftControls=HashMap<Int,Parameter>()
        val actions=HashMap<String,String>()
        val buttonDown=HashSet<String>()
        var trigger:List<Int> = emptyList()
        var triggerStage=""
        val candidate=ArrayList<Int>()
        var triggerSince=-1L
        var command=false
        val down=HashSet<Int>()
        val channels=HashMap<Int,Channel>()
        val controls=HashMap<Int,Parameter>()
        val pots=HashMap<Pair<Int,Int>,Pickup>()
    }
    private val devices=LinkedHashMap<String,Device>()
    private var profileChanged=false
    fun takeProfileChange():Boolean=profileChanged.also { profileChanged=false }
    private var profiles:Map<*,*> = emptyMap<Any,Any>()
    fun migrate(id:String,legacyPrefix:String,legacy:Map<*,*>?=null) {
        if(id in profiles)return
        val matches=profiles.entries.filter { it.key.toString().startsWith("$legacyPrefix:") }
        val old=(matches.singleOrNull()?.value as? Map<*,*>) ?: legacy ?: return
        val trigger=old["trigger"] ?: if(old["a"] is Number && old["b"] is Number)listOf(old["a"],old["b"]) else emptyList<Int>()
        profiles=profiles.entries.associate { it.key.toString() to it.value }+(id to (old.entries.associate { it.key.toString() to it.value }+("trigger" to trigger)))
        devices[id]?.let(::applyProfile);profileChanged=true
    }
    fun restore(raw:Map<*,*>) { profiles=raw;for(d in devices.values)applyProfile(d) }
    private fun applyProfile(d:Device) {
        val p=profiles[d.id] as? Map<*,*> ?: return
        d.fixed=(p["part"] as? Number)?.toInt()?.takeIf { it in 0..3 }
        d.modifier=p["modifier"] as? String
        (p["shift_cc"] as? Map<*,*>)?.forEach { (cc,param) -> val key=cc.toString().toIntOrNull();val value=runCatching { Parameter.valueOf(param.toString().uppercase()) }.getOrNull();if(key!=null && key in 0..119 && value!=null)d.shiftControls[key]=value }
        d.trigger=(p["trigger"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt()?.takeIf { n -> n in 0..127 } }?.distinct()?.takeIf { it.size==2 } ?: emptyList()
        (p["actions"] as? Map<*,*>)?.forEach { (key,action) -> if(action.toString() in actionNames)d.actions[key.toString()]=action.toString() }
        (p["cc"] as? Map<*,*>)?.forEach { (cc,param) ->
            val n=cc.toString().toIntOrNull()
            val key=runCatching { Parameter.valueOf(param.toString().uppercase()) }.getOrNull()
            if(n!=null && n in 0..119 && key!=null)d.controls[n]=key
        }
    }
    fun connect(id:String,label:String) {
        require(id.length in 1..72)
        val d=devices[id] ?: Device(id,label.take(80)).also { devices[id]=it;applyProfile(it) }  // no pin to drums for an SMC-PAD any more: its surface (SMC-PAD plan PD5) picks parts
        d.connected=true;d.label=label.take(80)
    }
    private fun send(d:Device,ch:Int,pitch:Int,velocity:Double,part:Int) {
        emit("note",mapOf("source" to "${d.id}/c$ch","part" to "$part","pitch" to "$pitch","velocity" to "$velocity"))
    }
    private fun off(d:Device,ch:Int,c:Channel,pitch:Int) {
        c.held.remove(pitch)?.let { send(d,ch,pitch,0.0,it) };c.sustained.remove(pitch)
    }
    fun disconnect(id:String) {
        val d=devices[id] ?: return
        d.channels.forEach { (ch,c) -> c.held.keys.toList().forEach { off(d,ch,c,it) } }
        d.channels.clear();d.connected=false;d.pots.clear();d.learn=null;d.learnAction=null;d.down.clear();d.command=false;d.triggerSince=-1;d.triggerStage="";d.buttonDown.clear();d.shifted=false
    }
    fun silence() {
        devices.values.forEach { d -> d.channels.forEach { (ch,c) ->c.held.keys.toList().forEach { off(d,ch,c,it) };c.sustain=false };d.channels.clear();d.down.clear();d.command=false;d.triggerSince=-1;d.buttonDown.clear();d.shifted=false }
    }
    fun releaseAll() { devices.keys.toList().forEach(::disconnect) }
    fun focusChanged() { devices.values.forEach { it.pots.clear() } }
    fun parameterChanged(parameter:Parameter) {
        devices.values.forEach { d -> d.pots.keys.filter { (cc,_) -> mapped(d,cc)==parameter || d.shiftControls[cc]==parameter }.toList().forEach { d.pots.remove(it) } }
    }
    fun assign(id:String,part:Int?) {
        require(part==null || part in 0..3)
        val d=devices[id] ?: error("controller disconnected")
        d.fixed=part;d.pots.clear()
    }
    fun learn(id:String,parameter:Parameter?) { (devices[id] ?: error("controller disconnected")).also { it.learn=parameter;it.learnAction=null } }
    private val actionNames=setOf("play","record","undo","mute","solo","redo","next_part","previous_part","next_pattern","visual_toggle","modifier")
    fun learnAction(id:String,action:String?) {
        require(action==null || action in actionNames)
        (devices[id] ?: error("controller disconnected")).also { it.learnAction=action;it.learn=null }
    }
    fun trigger(id:String,stage:String) {
        val d=devices[id] ?: error("controller disconnected")
        require(stage in listOf("learn","confirm","cancel","remove"))
        when(stage) {
            "learn" -> { d.triggerStage="learn";d.candidate.clear();d.command=false;d.triggerSince=-1 }
            "confirm" -> { require(d.candidate.size==2);d.trigger=d.candidate.toList();d.triggerStage="";d.down.clear() }
            "cancel" -> { d.triggerStage="";d.candidate.clear();d.down.clear() }
            "remove" -> { d.trigger=emptyList();d.triggerStage="";d.down.clear();d.command=false }
        }
    }
    private fun action(d:Device,name:String) {
        val p=selected()
        when(name) {
            "next_part","previous_part" -> emit("select",mapOf("source" to d.id,"part" to "${(p+if(name=="next_part")1 else 3)%4}"))
            else -> emit(name,mapOf("source" to d.id,"part" to "${d.fixed ?: p}"))
        }
    }
    fun pump() {
        val now=clock()
        devices.values.filter { it.connected }.forEach { d ->
            val held=d.trigger.size==2 && d.trigger.all { it in d.down }
            if(!held) { d.triggerSince=-1;d.command=false }
            else if(d.triggerStage.isEmpty()) {
                if(d.triggerSince<0)d.triggerSince=now
                if(now-d.triggerSince>=500 && !d.command) {
                    d.command=true
                    d.channels.forEach { (ch,c) -> d.trigger.forEach { off(d,ch,c,it) } }
                }
            }
        }
    }
    private fun mapped(d:Device,cc:Int):Parameter?=(if(d.shifted)d.shiftControls[cc] else null) ?: d.controls[cc] ?: when(cc) {
        1->Parameter.LFO_DEPTH;74->Parameter.CUTOFF;71->Parameter.RESONANCE
        7->Parameter.LEVEL;10->Parameter.PAN;91->Parameter.REVERB;else->null
    }
    fun midi(id:String,status:Int,a:Int,b:Int) {
        if(a !in 0..127 || b !in 0..127)return
        val d=devices[id] ?: return
        if(!d.connected)return
        d.seen=clock()
        if(status in listOf(0xfa,0xfb,0xfc)) { emit(if(status==0xfc)"stop" else "start",mapOf("source" to d.id,"part" to "${d.fixed ?: selected()}"));return }
        val ch=status and 15;val c=d.channels.getOrPut(ch) { Channel() }
        val part=d.fixed ?: selected()
        val kind=status and 0xf0
        val isNote=kind==0x90 || kind==0x80
        val on=if(isNote)kind==0x90 && b>0 else b>=64
        val control=if(isNote)"note:$ch:$a" else "cc:$ch:$a"
        if(isNote) { if(on)d.down+=a else d.down-=a }
        if(isNote && d.triggerStage.isNotEmpty()) {
            if(on && d.triggerStage=="learn" && a !in d.candidate) { d.candidate+=a;if(d.candidate.size==2)d.triggerStage="confirm" }
            if(!on)off(d,ch,c,a)
            return
        }
        if(isNote && a in d.trigger) { pump();if(!on)off(d,ch,c,a);return }
        if(control==d.modifier) { d.shifted=on;d.pots.clear();return }
        val actionControl=if(d.shifted)"shift:$control" else control
        if(d.learnAction!=null && (isNote || kind==0xb0) && on) {
            if(d.learnAction=="modifier")d.modifier=control else d.actions[actionControl]=d.learnAction!!;profileChanged=true;d.learnAction=null;d.buttonDown+=control;return
        }
        d.actions[actionControl]?.let { mapped ->
            if(on && d.buttonDown.add(control))action(d,mapped)
            if(!on)d.buttonDown-=control
            return
        }
        pump()
        if(isNote && d.command) {
            if(on && a !in d.trigger)listOf("next_part","previous_part","play","record","undo","redo","next_part","previous_part","mute","solo","next_pattern").getOrNull(a%12)?.let { action(d,it) }
            if(!on)off(d,ch,c,a)
            return
        }
        when(status and 0xf0) {
            0x90,0x80 -> {
                val on=status and 0xf0==0x90 && b>0
                if(on) { off(d,ch,c,a);c.held[a]=part;send(d,ch,a,b/127.0,part) }
                else if(c.sustain) { if(a in c.held)c.sustained+=a } else off(d,ch,c,a)
            }
            0xb0 -> when(a) {
                64 -> { c.sustain=b>=64;if(!c.sustain)c.sustained.toList().forEach { off(d,ch,c,it) } }
                120,123 -> { c.held.keys.toList().forEach { off(d,ch,c,it) };c.sustain=false }
                else -> {
                    d.learn?.let { if(d.shifted)d.shiftControls[a]=it else d.controls[a]=it;profileChanged=true;d.learn=null;d.pots.clear() }
                    val p=mapped(d,a) ?: return
                    d.pots.getOrPut(a to part) { Pickup() }.accept(b/127.0,value(part,p))?.let { v ->
                        emit("parameter",mapOf("source" to d.id,"part" to "$part","parameter" to p.name.lowercase(),"value" to "$v"))
                    }
                }
            }
        }
    }
    fun snapshot()=devices.values.map { d -> mapOf("id" to d.id,"label" to d.label,"connected" to d.connected,
        "part" to (d.fixed ?: selected()),"follow" to (d.fixed==null),"seen_ms" to d.seen,
        "learning" to (d.learnAction ?: d.learn?.name?.lowercase()),"command" to d.command,
        "trigger_stage" to d.triggerStage,"trigger" to d.trigger,"candidate" to d.candidate.toList(),
        "trigger_progress" to if(d.triggerSince<0)0.0 else ((clock()-d.triggerSince)/500.0).coerceIn(0.0,1.0),
        "actions" to d.actions.toMap(),"modifier" to d.modifier,"shifted" to d.shifted,"cc" to d.controls.mapKeys { it.key.toString() }.mapValues { it.value.name.lowercase() },"trigger" to d.trigger,"actions" to d.actions.toMap(),"modifier" to d.modifier,"shift_cc" to d.shiftControls.mapKeys { it.key.toString() }.mapValues { it.value.name.lowercase() }) }
    fun profiles()=profiles.entries.associate { it.key.toString() to it.value }+devices.values.associate { d -> d.id to mapOf("part" to d.fixed,"cc" to d.controls.mapKeys { it.key.toString() }.mapValues { it.value.name.lowercase() },"trigger" to d.trigger,"actions" to d.actions.toMap(),"modifier" to d.modifier,"shift_cc" to d.shiftControls.mapKeys { it.key.toString() }.mapValues { it.value.name.lowercase() }) }

    /**
     * What device [id] learned, in the form [snapshot] gives it (cc, shift_cc, actions, modifier, trigger), plus whether
     * its modifier is held and what it is learning now; null when it has learned nothing here. For [covers].
     */
    fun rules(id:String):Map<String,Any?>? {
        val d=devices[id] ?: return (profiles[id] as? Map<*,*>)?.entries?.associate { it.key.toString() to it.value }
        return mapOf("cc" to d.controls.mapKeys { it.key.toString() },"shift_cc" to d.shiftControls.mapKeys { it.key.toString() },
            "actions" to d.actions,"modifier" to d.modifier,"trigger" to d.trigger,"shifted" to d.shifted,
            "learning" to (d.learnAction ?: d.learn?.name?.lowercase()),"trigger_stage" to d.triggerStage)
    }

    companion object {
        private val ACTIONS=setOf("play","record","undo","mute","solo","redo","next_part","previous_part","next_pattern","visual_toggle","modifier")

        /**
         * True when a device's learned [rules] (from [rules] or a host's snapshot) own the MIDI message [status] [a]:
         * a learned knob or button, the modifier (and what it shifts while held), the command trigger's notes, or
         * any message while it is learning one (SMC-PAD plan PD5: "learned profiles still win" over the pad's surface).
         */
        fun covers(rules:Map<*,*>?,status:Int,a:Int):Boolean {
            if(rules==null)return false
            val kind=status and 0xf0;val note=kind==0x90 || kind==0x80;val cc=kind==0xb0
            if(!note && !cc)return false
            (rules["learning"] as? String)?.takeIf { it.isNotEmpty() }?.let { return it in ACTIONS || cc }
            if(note && (rules["trigger_stage"] as? String).orEmpty().isNotEmpty())return true
            val control="${if(note)"note" else "cc"}:${status and 15}:$a"
            val actions=rules["actions"] as? Map<*,*>
            if(actions?.containsKey(control)==true || rules["modifier"]==control)return true
            val shifted=rules["shifted"]==true
            if(shifted && actions?.containsKey("shift:$control")==true)return true
            if(cc && ((rules["cc"] as? Map<*,*>)?.containsKey("$a")==true || (shifted && (rules["shift_cc"] as? Map<*,*>)?.containsKey("$a")==true)))return true
            return note && (rules["trigger"] as? List<*>)?.any { (it as? Number)?.toInt()==a }==true
        }
    }
}
