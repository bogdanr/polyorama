package io.github.bogdanr.polyorama.agent.instrument

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.launcher.L10n

class InstrumentActivity : Activity() {
    companion object { @Volatile var current: InstrumentActivity?=null; private set }
    private lateinit var wall: InstrumentWall
    override fun attachBaseContext(base:Context)=super.attachBaseContext(L10n.wrap(base))
    override fun onCreate(state:Bundle?) {
        super.onCreate(state); current=this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wall=InstrumentWall(this); setContentView(wall)
    }
    override fun onResume() { super.onResume(); KeyBus.attach(this); wall.resume() }
    override fun onPause() { KeyBus.detach(this); AgentService.instance?.instrument?.pauseWall(); wall.pause(); super.onPause() }
    override fun onDestroy() { if(current===this)current=null; super.onDestroy() }
    override fun onKeyDown(code:Int,e:KeyEvent):Boolean {
        val hub=AgentService.instance?.instrument ?: return super.onKeyDown(code,e)
        if(code==KeyEvent.KEYCODE_BACK) { finish(); return true }
        if(e.repeatCount==0) when(code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> hub.handle("POST",mapOf("action" to "select","part" to ((hub.selected+3)%4).toString(),"source" to "wall"))
            KeyEvent.KEYCODE_DPAD_RIGHT -> hub.handle("POST",mapOf("action" to "select","part" to ((hub.selected+1)%4).toString(),"source" to "wall"))
            KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> hub.handle("POST",mapOf("action" to "play"))
            KeyEvent.KEYCODE_DPAD_UP -> hub.handle("POST",mapOf("action" to "view","view" to listOf("jam","compose","shape")[(listOf("jam","compose","shape").indexOf(hub.view)+1)%3]))
            KeyEvent.KEYCODE_DPAD_DOWN -> hub.handle("POST",mapOf("action" to "record"))
            else -> return super.onKeyDown(code,e)
        }
        return true
    }
}
