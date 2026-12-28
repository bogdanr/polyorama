# Install

There are two ways. **Setup** does everything on the projector itself and roots it. **Only the app** changes nothing else, but a few permissions have to be given once from a computer.

## With Polyorama Setup

For the Magcubic HY300 Pro, HY300 Pro+, HY350, HY350 Max, HY450 and HY450 Max.

1. Download [polyorama-setup.apk](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-setup.apk) and copy it to a USB stick formatted as FAT32.
2. Put the stick in the projector and leave it in until the end. Setup saves the projector's original boot image on it.
3. Open the projector's file manager, then the file. Allow the install if it asks.
4. Press **Set up this projector**. Do not cut the power while it works.
5. When it says **Almost done!**, unplug the power cable, wait 5 seconds and plug it back in. It finishes by itself in about a minute.
6. Keep the folder `polyorama-recovery` from the stick somewhere safe. It belongs to this projector only. [What it is for](recovery.md).

Setup looks at the chip, the Android version and the board before it writes anything. If it does not know them, it stops and changes nothing. **Survey** does only that check.

### What Setup changes

- Installs Polyorama and makes it the home screen.
- Installs a small helper that restarts Polyorama if it ever stops.
- Roots the projector with [Magisk](https://github.com/topjohnwu/Magisk) 30.7, the unchanged official release, by changing the boot image the projector is running from.
- Shows the Polyorama picture while the projector starts, on the models that allow it.
- Removes `com.hotack.silentsdk` and `com.hotack.screensaversdk` if the projector has them: the hidden loaders described by [security researchers](../README.md#the-malware).
- Blocks the addresses of the maker's store, advertising and telemetry, and those published for the malware.
- Closes the maker's debug console, which anyone on your network could reach without a password, and turns off `qw`, a hidden program that gives root to the maker's apps without asking.
- Turns off apps you are unlikely to miss: the maker's app store, updater, advertising and telemetry services, factory tests, AirPlay, DLNA and Miracast receivers, printing, and trial apps. **Google Play is turned off too.** The full list, with a reason for each, is in the [profiles](../android/provisioner/profiles).
- Removes a few of them for good: the factory tests, the OfficeSuite trial, and a Google Cast receiver that only crashes on these projectors. Polyorama has its own, for casting YouTube from a phone.

An app that was turned off can be turned on again from a computer, for example Google Play:

```sh
adb shell pm enable com.android.vending
```

## Only the app

1. Install [polyorama-projector.apk](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-projector.apk) from a USB stick, or with `adb install`.
2. From a computer with [adb](https://developer.android.com/tools/adb), once (some models have no adb switch in their settings; use Setup there):

   ```sh
   adb connect <projector>
   P=io.github.bogdanr.polyorama.agent
   adb shell dpm set-active-admin $P/.AdminReceiver           # the safe way to sleep
   adb shell appops set $P WRITE_SETTINGS allow                # Android's own idle sleep stays off
   adb shell appops set $P RUN_IN_BACKGROUND allow
   adb shell appops set $P SYSTEM_ALERT_WINDOW allow           # the black screen while the lamp is off
   adb shell cmd notification allow_listener $P/$P.journey.MediaListener   # a film keeps the lamp on
   adb shell dumpsys deviceidle whitelist +$P                  # it guards the lamp, so it must keep running
   ```
3. Press Home on the remote and choose Polyorama, then **Always**.

What you go without: updates ask for a confirmation at the wall, the maker's services keep running, and the web page needs its port in the address (`http://<projector>:8400`).

## The web page

On a phone or computer on the same Wi-Fi, open `http://polyorama.local`, or `http://polyorama.local:8400` if no projector is rooted. [What is in it](web-ui.md).

## Another projector

Install Polyorama on it and connect it to the same Wi-Fi. A home that is open for joining takes it in by itself. Otherwise, add it under Settings → Connections with the code shown on its wall. Then drag its picture to the wall it points at, under Room → Room setup.

## Updates

A rooted projector fetches new versions by itself. Without root, it asks at the wall first.

## Remove it

Without Polyorama nothing guards Android's idle sleep, which turns into a full shutdown on some of these projectors. So switch that sleep off first:

```sh
adb shell settings put system screen_off_timeout 2147483647
curl -X POST http://<projector>:8400/api/admin/remove
adb uninstall io.github.bogdanr.polyorama.agent
```

On a projector that was set up with Setup, turn the maker's home screen back on before you uninstall, or there is no home screen left. To undo the root, put the original boot image back [from the stick](recovery.md).

## Usage statistics

Polyorama tells its makers which scenes and apps are used and for how long, the projector's model, the app version, how many projectors the home has, and what is connected to them (Kinect, speakers, controllers). It is **on from the start**. Turn it off in Settings > System > Maintenance, on the web page: the switch is for the whole home.

- The same place shows the next report exactly as it goes out, and **Delete my data** turns statistics off and deletes everything your projectors sent.
- Each projector is known by the day it was installed and four random characters. The server also keeps the internet address and the country the report came from.
- Never sent: names, serial numbers, anything labelled 18+, headband readings, or lesson results unless you turn that on for a child.

**Lessons are apart.** On a child's page a parent can turn on *Send progress, to improve the lessons*. It is off until then. The answers go without the name, the projector or the internet address; turning it off deletes them, and none are kept longer than a year.

The code of both sides is here: [what is counted](../android/core/src/main/kotlin/io/github/bogdanr/polyorama/core/stats/UsageStats.kt) and [the server](../android/tools/stats).
