package io.github.bogdanr.polyorama.agent.instrument

import android.media.midi.*
import android.os.Handler
import android.os.Looper
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.bluetooth.MidiFrames

/** USB MIDI joins the same action path as BLE; Bluetooth's existing owner remains authoritative. */
class InstrumentMidi(private val svc:AgentService,private val hub:InstrumentHub) {
    private val main=Handler(Looper.getMainLooper())
    private val manager=svc.getSystemService(MidiManager::class.java)
    private val devices=HashMap<Int,MidiDevice>()
    private var started=false
    private val callback=object:MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info:MidiDeviceInfo)=open(info)
        override fun onDeviceRemoved(info:MidiDeviceInfo) {
            devices.remove(info.id)?.close(); hub.disconnect(source(info))
        }
    }
    private fun source(info:MidiDeviceInfo):String {
        val p=info.properties
        return "midi:usb:"+(p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty()+":"+p.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty()+":"+info.id).take(80)
    }
    fun start() { main.post {
        if(started)return@post
        started=true; manager?.registerDeviceCallback(callback,main)
        manager?.devices?.forEach(::open)
    } }
    private fun open(info:MidiDeviceInfo) {
        if(!started || info.type!=MidiDeviceInfo.TYPE_USB || devices.containsKey(info.id))return
        manager?.openDevice(info,{ dev ->
            if(dev==null)return@openDevice
            if(!started) { dev.close(); return@openDevice }
            devices[info.id]=dev
            hub.labelSurface(source(info),info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty())
            for(port in 0 until info.outputPortCount) {
                val framer=MidiFrames()
                dev.openOutputPort(port)?.connect(object:MidiReceiver() {
                    override fun onSend(msg:ByteArray,offset:Int,count:Int,timestamp:Long) {
                        framer.feed(msg,offset,count) { st,a,b -> hub.midi(source(info),st,a,b) }
                    }
                })
            }
        },main)
    }
    fun stop() { main.post {
        if(started)manager?.unregisterDeviceCallback(callback)
        started=false
        devices.values.forEach { hub.disconnect(source(it.info)); it.close() }; devices.clear()
    } }
}
