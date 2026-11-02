package io.github.bogdanr.polyorama.remote

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.*
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import io.github.bogdanr.polyorama.core.bluetooth.MidiFrames
import java.util.UUID

/** Native MIDI goes directly to the instrument, never through WebView polling or HTTP. */
class PhoneMidi(private val context:Context,private val connected:(String,String)->Unit,
    private val removed:(String)->Unit,private val message:(String,Int,Int,Int)->Unit,
    private val scanResult:(List<Map<String,String>>,String)->Unit) {
    private val main=Handler(Looper.getMainLooper())
    private val manager=context.getSystemService(MidiManager::class.java)
    private val bluetooth=context.getSystemService(BluetoothManager::class.java)
    private data class Link(val device:MidiDevice,val ports:List<MidiOutputPort>,val ids:List<String>,val endpoint:String?)
    private val links=HashMap<Int,Link>()
    private val opening=HashMap<Int,Long>()
    private var requestSequence=0L
    private val found=LinkedHashMap<String,android.bluetooth.BluetoothDevice>()
    private var active=false
    private var generation=0
    private var scanning=false
    private val callback=object:MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info:MidiDeviceInfo) { if(info.type==MidiDeviceInfo.TYPE_USB)open(info) }
        override fun onDeviceRemoved(info:MidiDeviceInfo) { opening.remove(info.id);close(info.id) }
    }
    private fun close(id:Int) {
        links.remove(id)?.let { link -> link.ids.forEach(removed);link.ports.forEach { runCatching { it.close() } };runCatching { link.device.close() } }
    }
    fun start() { main.post {
        if(active)return@post
        active=true;generation++;manager?.registerDeviceCallback(callback,main)
        manager?.devices?.filter { it.type==MidiDeviceInfo.TYPE_USB }?.forEach(::open)
    } }
    private fun open(info:MidiDeviceInfo) {
        if(!active || info.id in links || opening.containsKey(info.id))return
        val token=generation;val request=++requestSequence;opening[info.id]=request
        manager?.openDevice(info,{ device ->
            if(opening[info.id]!=request) { device?.close();return@openDevice }
            opening.remove(info.id);if(device!=null)attach(device,token,null)
        },main)
    }
    private fun attach(device:MidiDevice,token:Int,bluetoothId:String?) {
        val info=device.info
        if(!active || token!=generation || info.id in links || (bluetoothId!=null && links.values.any { it.endpoint==bluetoothId })) { device.close();return }
        val label=info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: context.getString(R.string.instrument_perf_midi_device)
        val identity=bluetoothId ?: listOf(info.properties.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER),label,info.properties.getString("serial_number")).joinToString(":")
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        val ports=ArrayList<MidiOutputPort>();val ids=ArrayList<String>()
        for(port in 0 until info.outputPortCount) {
            val output=device.openOutputPort(port) ?: continue
            var id="midi:phone:$hash:$port"
            if(links.values.any { id in it.ids })id+="-${info.id}"
            val framer=MidiFrames(transport=true)
            val source=id
            output.connect(object:MidiReceiver() {
                override fun onSend(data:ByteArray,offset:Int,count:Int,timestamp:Long) {
                    synchronized(framer) { framer.feed(data,offset,count) { st,a,b -> message(source,st,a,b) } }
                }
            })
            ports+=output;ids+=id;connected(id,if(info.outputPortCount>1)"$label · ${port+1}" else label)
        }
        links[info.id]=Link(device,ports,ids,bluetoothId)
    }
    fun stop() { main.post {
        active=false;generation++;stopScan()
        manager?.unregisterDeviceCallback(callback);links.keys.toList().forEach(::close);opening.clear()
    } }
    private val scanner get()=bluetooth?.adapter?.bluetoothLeScanner
    private val scan=object:ScanCallback() {
        override fun onScanResult(type:Int,result:android.bluetooth.le.ScanResult) {
            if(!active || !scanning)return
            try { found[result.device.address]=result.device;publish("") }catch(_:SecurityException) { stopScan();publish("midi_permission") }
        }
        override fun onScanFailed(errorCode:Int) { scanning=false;publish("midi_scan_failed") }
    }
    private fun publish(error:String) {
        val list=found.map { (address,device) -> mapOf("id" to address,"label" to (runCatching { device.name }.getOrNull() ?: context.getString(R.string.instrument_perf_midi_device))) }
        scanResult(list,error)
    }
    fun scan() { main.post {
        if(!active)return@post
        try {
            stopScan();found.clear();scanning=true
            val service=ParcelUuid(UUID.fromString("03b80e5a-ede8-4b33-a751-6ce34ec4c700"))
            val scanner=scanner
            if(scanner==null) { scanning=false;publish("midi_bluetooth_off");return@post }
            scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(service).build()),ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan)
            publish("");main.postDelayed({ stopScan() },10000)
        }catch(_:SecurityException) { scanning=false;publish("midi_permission") }
    } }
    private fun stopScan() { if(scanning)runCatching { scanner?.stopScan(scan) };scanning=false }
    fun connectBle(id:String) { main.post {
        val device=found[id] ?: return@post
        val token=generation
        try { manager?.openBluetoothDevice(device,{ midi -> if(midi!=null)attach(midi,token,id) else publish("midi_connect_failed") },main) }
        catch(_:SecurityException) { publish("midi_permission") }
    } }
}
