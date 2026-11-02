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
    private val identities=HashMap<Int,String>()
    private var started=false
    private var generation=0L
    private var sequence=0L
    private val opening=HashMap<Int,Long>()
    private val callback=object:MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info:MidiDeviceInfo)=open(info)
        override fun onDeviceRemoved(info:MidiDeviceInfo) {
            opening.remove(info.id);devices.remove(info.id)?.close(); for(port in 0 until info.outputPortCount)hub.disconnect(source(info)+":$port");identities.remove(info.id)
        }
    }
    private fun source(info:MidiDeviceInfo):String {
        val p=info.properties
        val identity=listOf(p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER),p.getString(MidiDeviceInfo.PROPERTY_PRODUCT),p.getString("serial_number")).joinToString(":")
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        return identities.getOrPut(info.id) { val base="midi:usb:$hash";if(base in identities.values)"$base:${info.id}" else base }
    }
    fun start() { main.post {
        if(started)return@post
        started=true;generation++; manager?.registerDeviceCallback(callback,main)
        manager?.devices?.forEach(::open)
    } }
    private fun open(info:MidiDeviceInfo) {
        if(!started || info.type!=MidiDeviceInfo.TYPE_USB || devices.containsKey(info.id) || opening.containsKey(info.id))return
        val token=generation;val request=++sequence;opening[info.id]=request
        manager?.openDevice(info,{ dev ->
            if(opening[info.id]!=request) { dev?.close();return@openDevice }
            opening.remove(info.id)
            if(dev==null)return@openDevice
            if(!started || generation!=token || devices.containsKey(info.id)) { dev.close(); return@openDevice }
            devices[info.id]=dev

            for(port in 0 until info.outputPortCount) {
                val framer=MidiFrames(transport=true)
                val id=source(info)+":$port"
                hub.labelSurface(id,info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty(),"midi:usb:"+info.properties.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER).orEmpty()+":"+info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT).orEmpty())
                dev.openOutputPort(port)?.connect(object:MidiReceiver() {
                    override fun onSend(msg:ByteArray,offset:Int,count:Int,timestamp:Long) {
                        synchronized(framer) { framer.feed(msg,offset,count) { st,a,b -> hub.midi(id,st,a,b) } }
                    }
                })
            }
        },main)
    }
    fun stop() { main.post {
        if(started)manager?.unregisterDeviceCallback(callback)
        started=false;generation++;opening.clear()
        devices.values.forEach { device -> for(port in 0 until device.info.outputPortCount)hub.disconnect(source(device.info)+":$port");device.close() }; devices.clear();identities.clear()
    } }
}
