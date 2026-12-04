package io.github.bogdanr.polyorama.agent.instrument

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.launcher.L10n

class InstrumentActivity : Activity() {
    companion object { @Volatile var current: InstrumentActivity?=null; private set }
    private lateinit var wall: InstrumentWall
    private lateinit var flow:io.github.bogdanr.polyorama.musicviz.LightFlowView
    /** The SMC-PAD's cheat sheet and corner chip (SMC-PAD plan PD5), over the screen and the light show alike. */
    private lateinit var padHud:SynthPadHud
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private val thermal=io.github.bogdanr.polyorama.musicviz.ThermalPolicy(io.github.bogdanr.polyorama.musicviz.Visualizer.Thermal())
    private var thermalAt=0L
    private var frameErrors=0
    private val frameBusy=java.util.concurrent.atomic.AtomicBoolean()
    private val frameIo=java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);task.run() },"instrument-visual-state").apply { isDaemon=true;priority=Thread.MIN_PRIORITY }
    }
    @Volatile private var latestFrame:Map<String,Any?> = emptyMap()
    private val tick=object:Runnable {
        override fun run() {
            val svc=AgentService.instance
            val hub=svc?.instrument
            if(svc!=null && !svc.lamp.lit) {
                wall.pause();wall.visibility=android.view.View.GONE
                flow.visibility=android.view.View.GONE
                handler.postDelayed(this,100);return
            }
            val visible=hub!=null && (hub.active && (!hub.isControlWall || hub.light.screen) || (intent.getBooleanExtra("visuals",false) || intent.data?.toString()=="polyorama://instrument/visuals"))
            if(visible && wall.visibility!=android.view.View.GONE){wall.pause();wall.visibility=android.view.View.GONE}
            if(!visible && wall.visibility!=android.view.View.VISIBLE){wall.visibility=android.view.View.VISIBLE;wall.resume()}
            flow.visibility=if(visible)android.view.View.VISIBLE else android.view.View.GONE
            if(visible && hub!=null)try {
                val at=android.os.SystemClock.elapsedRealtime()
                if(at-thermalAt>2000) {
                    thermalAt=at
                    val temp=runCatching { java.io.File("/sys/class/thermal/thermal_zone0/temp").readText().trim().toDouble()/1000 }.getOrDefault(0.0)
                    thermal.update(at,temp,2)
                }
                val labels=mapOf("spectacle" to getString(R.string.instrument_light_spectacle),"explore" to getString(R.string.instrument_light_explore),
                    "pin" to getString(R.string.instrument_light_pin),"back" to getString(R.string.instrument_light_back),
                    "observed" to getString(R.string.instrument_light_observed),"conceptual" to getString(R.string.instrument_light_conceptual),
                    "parts" to listOf(R.string.instrument_drums,R.string.instrument_bass,R.string.instrument_chords,R.string.instrument_lead).map { getString(it) },
                    "atlas" to mapOf(
                    "Sources" to getString(R.string.instrument_atlas_sources),"Level" to getString(R.string.instrument_atlas_level),
                    "Envelope" to getString(R.string.instrument_atlas_envelope),"Filter" to getString(R.string.instrument_atlas_filter),
                    "Cutoff" to getString(R.string.instrument_cutoff),"Resonance" to getString(R.string.instrument_resonance),
                    "Attack" to getString(R.string.instrument_attack),"Decay" to getString(R.string.instrument_decay),"Sustain" to getString(R.string.instrument_sustain),"Level" to getString(R.string.instrument_level),"Feedback" to getString(R.string.instrument_feedback),
                    "Native output ×8" to (getString(R.string.instrument_journey_native)+" ×8"),"No observation" to getString(R.string.instrument_journey_unavailable),"Shaping" to getString(R.string.instrument_journey_shaping),"Space" to getString(R.string.instrument_journey_space),
                    "Held" to getString(R.string.instrument_journey_held),"Release" to getString(R.string.instrument_journey_release),
                    "Preset harmonics" to getString(R.string.instrument_journey_harmonics),"Native output" to getString(R.string.instrument_journey_native),
                    "Preset model · live note gate · observed output" to getString(R.string.instrument_journey_model),
                    "Drive" to "Drive","Chorus" to "Chorus","Delay" to "Delay","Reverb" to "Reverb",
                    "Out" to getString(R.string.instrument_atlas_out),"Oscillators" to getString(R.string.instrument_atlas_oscillators),
                    "Harmonics" to getString(R.string.instrument_atlas_harmonics),"Recorded hits" to getString(R.string.instrument_atlas_recorded),"Mixed hits" to getString(R.string.instrument_atlas_mixed),"Pulse" to getString(R.string.instrument_atlas_pulse),"Saw" to getString(R.string.instrument_atlas_saw),"Sub" to "Sub",
                    "Kick" to getString(R.string.instrument_kick),"Snare" to getString(R.string.instrument_snare),"Closed hat" to getString(R.string.instrument_hat),"Open hat" to getString(R.string.instrument_hat),"Clap" to getString(R.string.instrument_clap),"Tom" to getString(R.string.instrument_tom),
                    "Mix" to getString(R.string.instrument_atlas_mix),"Output" to getString(R.string.instrument_atlas_output),
                    "Combined voice" to getString(R.string.instrument_atlas_combined),"Native signal" to getString(R.string.instrument_atlas_native),
                    "Preset dynamics" to getString(R.string.instrument_atlas_dynamics),"Patch-authored envelopes" to getString(R.string.instrument_atlas_authored),
                    "FM operators" to getString(R.string.instrument_atlas_fm),"Room signal" to getString(R.string.instrument_atlas_room),"Hit dynamics" to getString(R.string.instrument_atlas_hits),
                    "Hit shape" to getString(R.string.instrument_atlas_hits)),
                    "stages" to listOf(R.string.instrument_light_source,R.string.instrument_filter,R.string.instrument_envelope,R.string.instrument_light_effects,R.string.instrument_light_space).map { getString(it) })
                val palette=(0..3).map { String.format("#%06x",io.github.bogdanr.polyorama.agent.launcher.Design.accent(it) and 0xffffff) }
                if(frameBusy.compareAndSet(false,true))try { frameIo.execute {
                    try {
                        val started=System.nanoTime()
                        latestFrame=hub.lightFrame()+mapOf("visual_state_ms" to (System.nanoTime()-started)/1e6)
                    }catch(e:Exception) { io.github.bogdanr.polyorama.agent.CrashLog.caught("instrument visual state",e) }
                    finally { frameBusy.set(false) }
                } }catch(_:java.util.concurrent.RejectedExecutionException) { frameBusy.set(false) }
                val frame=latestFrame
                if(frame.isNotEmpty())flow.frame(frame+mapOf("labels" to labels,"palette" to palette,"visual_fps" to if(thermal.hot || thermal.drop>0)15 else 20,"can_control" to hub.isControlWall,"atlas_follow" to true))
                frameErrors=0
            }catch(e:Exception) { io.github.bogdanr.polyorama.agent.CrashLog.caught("instrument light",e);frameErrors++;if(frameErrors>=3){finish();return} }
            handler.postDelayed(this,if(!visible)100 else if(thermal.hot || thermal.drop>0)66 else 50)
        }
    }
    fun visualStatus():Map<String,Any> = if(::flow.isInitialized)flow.status+mapOf("visible" to flow.isShown) else emptyMap()
    override fun attachBaseContext(base:Context)=super.attachBaseContext(L10n.wrap(base))
    override fun onCreate(state:Bundle?) {
        super.onCreate(state); current=this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wall=InstrumentWall(this)
        flow=io.github.bogdanr.polyorama.musicviz.LightFlowView(this) { key,value ->
            val hub=AgentService.instance?.instrument
            if(key=="error") {
                io.github.bogdanr.polyorama.agent.CrashLog.caught("instrument light",IllegalStateException(value));finish()
            } else if(key=="back")hub?.control(mapOf("action" to "visual_control","screen" to "0"))
            else hub?.control(mapOf("action" to "visual_control",key to value))
        }
        val container=android.widget.FrameLayout(this)
        container.addView(wall,android.widget.FrameLayout.LayoutParams(-1,-1))
        container.addView(flow,android.widget.FrameLayout.LayoutParams(-1,-1))
        padHud=SynthPadHud(this)
        container.addView(padHud,android.widget.FrameLayout.LayoutParams(-1,-1))
        setContentView(container)
    }
    override fun onResume() { super.onResume(); KeyBus.attach(this); wall.resume();padHud.resume();flow.onResume();handler.post(tick) }
    override fun onPause() { KeyBus.detach(this); AgentService.instance?.instrument?.pauseWall(); wall.pause();padHud.pause();handler.removeCallbacks(tick);flow.onPause(); super.onPause() }
    override fun onDestroy() { if(current===this)current=null;frameIo.shutdownNow();latestFrame=emptyMap();flow.dispose(); super.onDestroy() }
    override fun onKeyDown(code:Int,e:KeyEvent):Boolean {
        val hub=AgentService.instance?.instrument ?: return super.onKeyDown(code,e)
        if(code==KeyEvent.KEYCODE_BACK) { if(hub.light.screen)hub.control(mapOf("action" to "visual_control","screen" to "0")) else finish(); return true }
        if(e.repeatCount==0) when(code) {
            KeyEvent.KEYCODE_MENU,KeyEvent.KEYCODE_V -> hub.control(mapOf("action" to "visual_control","screen" to if(hub.light.screen)"0" else "1"))
            KeyEvent.KEYCODE_DPAD_LEFT -> hub.control(mapOf("action" to "select","part" to ((hub.selected+3)%4).toString(),"source" to "wall"))
            KeyEvent.KEYCODE_DPAD_RIGHT -> hub.control(mapOf("action" to "select","part" to ((hub.selected+1)%4).toString(),"source" to "wall"))
            KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> hub.control(mapOf("action" to "play"))
            KeyEvent.KEYCODE_DPAD_UP -> if(flow.visibility==android.view.View.VISIBLE)flow.nextStage() else hub.control(mapOf("action" to "view","view" to listOf("jam","compose","shape")[(listOf("jam","compose","shape").indexOf(hub.view)+1)%3]))
            KeyEvent.KEYCODE_DPAD_DOWN -> hub.control(mapOf("action" to "record"))
            else -> return super.onKeyDown(code,e)
        }
        return true
    }
}
