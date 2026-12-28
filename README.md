<div align="center">

# Polyorama

**Another atmosphere for your room, from one cheap projector or several.**

<img src="site/img/home3.webp" alt="Five walls in a row: an ice age valley at night, with mammoths walking under the northern lights">

</div>

Polyorama is a free Android app for the Magcubic HY300, HY350 and HY450. It turns a room into Christmas in a snowy town, a graveyard for Halloween, an art gallery, a museum of archaeology, a place for Kinect games, for children's lessons, or for making music. One projector is enough, and YouTube and Plex are still there. Put up a second one and the same world carries on across the corner, up to twelve in a room, with no computer in between.

It also **clears out the malware these projectors ship with**: [what is on them, and what happens to it](#the-malware).

**[See it on the web site](https://bogdan.nimblex.net/polyorama/)** ([în română](https://bogdan.nimblex.net/polyorama/ro/))

### [Download Polyorama Setup](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-setup.apk)

Copy it to a USB stick, open it on the projector and press one button. Read [what it changes](docs/install.md#what-setup-changes) first: it roots the projector.

Other files: [the app alone, without root](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-projector.apk), [the phone app](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-phone.apk).

## What the room can be

<table>
<tr>
<td width="50%"><img src="site/img/globe.webp" alt="A snowy square at night with a lit Christmas tree"></td>
<td width="50%"><img src="site/img/halloween.webp" alt="A foggy graveyard at night with a lantern and the full moon"></td>
</tr>
<tr>
<td valign="top"><b>Christmas</b><br>A Transylvanian town in the snow, with carolers and a sleigh. After January 7 the tree is gone and it is simply winter.</td>
<td valign="top"><b>Halloween</b><br>A graveyard in the fog. Mostly nothing happens.</td>
</tr>
<tr>
<td width="50%"><img src="site/img/gallery.webp" alt="A Monet in a silver frame with a museum label beside it"></td>
<td width="50%"><img src="site/img/museum.webp" alt="The mask of Tutankhamun with a museum label beside it"></td>
</tr>
<tr>
<td valign="top"><b>An art gallery</b><br>Collections from the Impressionists to Romanian painters, each work in a frame of its time. Or your own photos, from Immich.</td>
<td valign="top"><b>A museum of archaeology</b><br>Thirty pieces scanned in 3D, at their real size when they fit on the wall.</td>
</tr>
<tr>
<td width="50%"><img src="site/img/kinect.webp" alt="Two stick men boxing, with life bars above them"></td>
<td width="50%"><img src="site/img/lesson.webp" alt="A word problem in Romanian drawn as bars, with five answers"></td>
</tr>
<tr>
<td valign="top"><b>Games with a Kinect</b><br>Boxing, Pong, painting on the wall with your hands, and exercises it counts for you.</td>
<td valign="top"><b>Lessons for children</b><br>Sums, times tables and word problems in English or Romanian; reading and touch typing in Romanian.</td>
</tr>
<tr>
<td width="50%"><img src="site/img/vms.webp" alt="Three waves flowing together into one bass note"></td>
<td width="50%"><img src="site/img/music.webp" alt="Blue rays of light bursting from the centre of a black wall"></td>
</tr>
<tr>
<td valign="top"><b>An instrument</b><br>VMS-1: drums, a bass and a sampler you can see, played from the remote, a phone or a MIDI pad.</td>
<td valign="top"><b>A light show for your music</b><br>Every wall moves with what is playing in the room.</td>
</tr>
</table>

There is also the Sun as the GONG observatories see it, a jungle, the Moon and planets, live cameras as windows, and a time machine with nine stops, from the dinosaurs to the future.

## The phone app

<img src="site/img/app-sampler.webp" alt="The sampler on a phone held sideways: sixteen sleeping faces, each one a sound">

[The Android app](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-phone.apk) is a remote for every projector, with the volume keys for the room. It moves YouTube from one wall to another, squares and focuses the picture, and plays scenes and music visuals on its own screen. VMS-1 is a whole instrument on it, on the walls or by itself.

Any phone on the same Wi-Fi opens the web page at `http://polyorama.local`. There is no account, and the projectors work without any cloud service. They do send [usage statistics](docs/install.md#usage-statistics), which you can turn off.

## What you can connect

All of it is optional. The menu shows what a device adds once it is connected.

| | |
|---|---|
| 5.1 or stereo USB sound card | Films in surround; scenes and games put each sound where it belongs in the room |
| Bluetooth speakers and headphones | Moved from one projector to another with a tap |
| DualShock 4 | Commands the room, with touchpad and motion sensors. Other controllers: buttons and sticks |
| Keyboard, mouse, touchpad | The menu, apps, typing lessons, painting with light |
| MIDI pads and keyboards | By USB or Bluetooth. The M-VAVE SMC-PAD also lights up |
| Kinect for Xbox 360 | Games, painting, exercises, and the lamp stays on while somebody is in the room |
| Muse 2, Muse S | Brain waves, pulse and breathing, live on the wall |
| Home Assistant | Every projector as a light, with scenes and a remote ([more](docs/home-assistant.md)) |

## The malware

Many of these projectors come with malware, or with an app store that can bring it in later. Researchers found apps that install others without asking, click on ads in the background and rent out your internet connection to strangers ([Kavan00](https://github.com/Kavan00/Android-Projector-C2-Malware), [Zane St. John](https://zanestjohn.com/blog/reing-with-claude-code), [HY310 teardown](https://hy310.rinkleff.dev/findings)). It is part of the system, so a factory reset brings it back. Magcubic [disagrees](https://www.magcubic.com/pages/official-statement-regarding-certain-apk-files-on-magcubic-hy300-series-products): it says these apps are not malware, and that its newer models do not have them.

Polyorama Setup removes the hidden loader if it finds it, turns off the maker's store, updater, advertising and tracking, and blocks their servers. On an HY300 that is about forty apps, counting the factory tests and trials. Polyorama checks again every time it starts. The app alone, without Setup, cleans nothing. [Everything Setup changes](docs/install.md#what-setup-changes).

## Projectors it was tested on

| Model | Android | Picture | Worth knowing |
|---|---|---|---|
| HY300 Pro, HY300 Pro+ | 11 | 1280 × 720 | The cheapest way in. Good after dark, too dim by day |
| HY350 | 11 | 1920 × 1080 | Focus also from the phone |
| HY350 Max | 14 | 1920 × 1080 | Has a camera: focuses and squares its picture by itself |
| HY450, HY450 Max | 14 | 1920 × 1080 | The same |

Models can be mixed in one room. Many projectors are sold under these names with other electronics inside. Setup checks the chip and the system first, and stops without changing anything if it does not know them.

## Install

1. Copy [polyorama-setup.apk](https://github.com/bogdanr/polyorama/releases/latest/download/polyorama-setup.apk) to a FAT32 USB stick and put the stick in the projector. Leave it in.
2. Open the projector's file manager, then the file.
3. Press **Set up this projector** and wait for **Almost done!** Do not cut the power meanwhile.
4. Unplug the power cable, wait 5 seconds, plug it back in. A minute later it asks for your language and Wi-Fi.

> [!WARNING]
> Setup changes the boot image and probably ends your warranty. It saves the original on the stick, in `polyorama-recovery`. Keep that folder: it is the [way back](docs/recovery.md) if the projector ever stops at the maker's logo.

[Installing without root, removing it, updates](docs/install.md)

## Read more

| | |
|---|---|
| [Install](docs/install.md), [recovery](docs/recovery.md) | Both ways in, everything Setup changes, and the way back |
| [The web page](docs/web-ui.md) | Library, room setup, the 3D room planner, music visuals |
| [Several projectors](docs/home.md) | How they find each other, which settings they share |
| [Lamp and light](docs/light.md) | When the lamp goes off, and using a projector as a room light |
| [Art gallery](docs/gallery.md) | Collections, frames, labels, making your own |
| [Home Assistant](docs/home-assistant.md) | The integration, through HACS |
| [API and MCP](docs/api.md) | REST, events, and tools for AI agents |
| [Build and contribute](docs/build.md) | Building the app, writing a scene or a light shape |

## Firmware facts and safety

The lamp, the fan and the power key of these projectors have traps: one wrong write can switch a projector off hot, or break its keystone. If you change anything about power, the lamp or the guard, read [the firmware notes](docs/firmware.md) first ([power](docs/firmware.md#power), [bl_power](docs/firmware.md#bl_power), [invariants](docs/firmware.md#invariants)).

## Help

[Open an issue](https://github.com/bogdanr/polyorama/issues) for a problem, or to say how it went on a model that is not in the table. Pull requests are welcome, one topic each.

## License

The source is under [GPL-3.0](LICENSE). Third-party code, models and images keep their own licences: see [credits](docs/credits.md).

Polyorama is not affiliated with or endorsed by Magcubic. Product names belong to their owners and are used only to say what the app runs on.
