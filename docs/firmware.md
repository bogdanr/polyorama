# Firmware facts and safety

These facts come from one firmware (HY300 Pro `.20260417`) and are why the app does what it does. They are the public subset of the hardware notes; the code comments cite these headings.

## power

`PhoneWindowManager` in the framework runs a fan watchdog every ~1.8 s. If the fan tachometer reads below a threshold while the lamp is on, it increments a counter and, after four hits, calls `PowerManager.shutdown()`. In practice: when Android goes to sleep the firmware switches the light source off and the fan stops, and about 7 seconds later the watchdog powers the whole projector off — a cold shutdown, not a sleep. A cold boot then takes about a minute.

Setting the property `sys.shutdown_backlight=1` disarms the watchdog, and on this firmware it also makes init switch the light source off (`bl_power=5`) and the fan stop, even while Android stays awake. The app's guard uses it in two places: right *after* Android falls asleep (well inside the 7-second window), and as the lamp-off itself, with Android awake. Either way the lamp is off with the watchdog disarmed: a real, instant, recoverable state instead of a shutdown.

The lamp comes back on with tvserver PQ 19 (`setBacklightEnable(1)`, about 0.1–0.25 s); after it, `bl_power` reads `6`, which looks the same as `0` on the wall. The guard re-arms the watchdog only once the fan is back.

The launcher owns the guard and the lamp: on a projector where Polyorama is installed it is the only thing that writes that property, and the guard always runs while the app runs (there is no mode to switch). Android's own idle sleep is switched off; the app's lamp-off replaces it. Lamp-off is refused only when it can't be guarded (the last property write failed), and the refusal says how to fix it.

## bl_power

`/sys/class/backlight/tv/bl_power` is the light source. It is world-writable, but **never write it**. Writing `0` to relight the lamp while Android is awake did not work on one firmware and rebooted the projector on `.20260417`. The safe ways to relight the lamp are tvserver PQ 19 with Android awake, and a full sleep → disarm → wake cycle through Android (the guard's recovery when PQ 19 doesn't bring it back).

Also never write `/sys/devices/platform/prj343x/sensor_offset`. Any write re-zeroes the tilt sensor to the current pose and breaks auto keystone; it can only be fixed from the OEM service menu.

## invariants

The guard's rules, whatever the implementation:

- Only disarm the watchdog once Android is asleep, or as an intended lamp-off (the disarm *is* the lamp-off).
- Never write `bl_power`.
- Never re-arm while a lamp-off is wanted.
- If the lamp stays off, recover with a sleep → disarm → wake cycle.
- Re-arm only when the fan peak is at least 200 and the lamp is lit (`bl_power=0`, or `6` after a PQ 19 relight) on two consecutive readings.

A few more things worth knowing:

- **Standby is not a low-power state.** The kernel never suspends, adb keeps working, and the SoC stays warm; only the lamp and fan stop. That is also why waking is instant. With the lamp off and Android awake the chip settles around 77 °C with the fan stopped, so the app relights at 80 °C.
- **No `adb reboot`** on a unit you are not standing in front of — on this firmware it can leave a projector off with no network and a dead power button. A framework restart (`setprop ctl.restart surfaceflinger`) is the soft alternative.
- **Thermals.** The CPU already sits near its first throttle trip while running. The app steps content down when it gets hot and reports it in the status.
- **The USB-A port is an OTG port in device mode by default.** It starts as a host at boot, then about 15 s later the firmware switches it to device mode (`persist.sys.usb0device=1`). Anything plugged in still looks connected but stops answering; a Kinect goes dark (LED off). For a Kinect or any other USB sensor, set `adb shell setprop persist.sys.usb0device 0` once and reboot with the device plugged in. The cost: that port can no longer act as a USB device (no adb or flashing over a USB A-A cable); adb over the network is unaffected. The web UI's Kinect tab shows the port mode and this fix.
