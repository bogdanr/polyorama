# Credits and licences

GPL-3.0-only. See [LICENSE](../LICENSE).

Bundled third-party code keeps its own license files next to its sources: libusb (LGPL-2.1-or-later) and libfreenect (Apache-2.0 / GPL-2.0 dual, used here under Apache-2.0).

The DualShock 4 drawn by Controller Live (`android/agent/src/main/assets/models/ds4.mesh`) is "PS4 Dualshock Controller" by Jeppe Hove-Nyborg, https://sketchfab.com/3d-models/b0cbb5caba6b4a6bb49c44cd27ff1aff, licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/); converted for Polyorama by `android/tools/ds4_mesh.py` (see that folder's `CREDITS.md`).

The Moon maps in `android/agent/src/main/assets/sky/` are derived from the CGI Moon Kit (LRO LROC WAC colour mosaic, LRO LOLA elevation), public domain. Credit: NASA's Scientific Visualization Studio, https://svs.gsfc.nasa.gov/4720. `android/tools/make_sky_assets.py` rebuilds them from the originals.

The Sun's H-alpha surface map (`android/agent/src/main/assets/sky/sun_halpha.webp`) is built from four full-disc H-alpha images of the Global Oscillation Network Group (https://gong2.nso.edu/HA/hag/): data acquired by GONG instruments operated by NISP/NSO/AURA/NSF with contribution from NOAA. `android/tools/make_sun_assets.py` rebuilds it from the originals.

The mask of Tutankhamun in the README and on the site is "Tutankhamon mask" by thedragon3d, https://sketchfab.com/3d-models/tutankhamon-mask-ff2de7e95c7648ca960b8902a7c7e748, licensed under CC BY 4.0; drawn by Polyorama. The scanned artefacts of Archaeology each have their own licence, listed in `android/tools/archeology/catalog.src.json`.

The fonts Cormorant Garamond and Jost are under the SIL Open Font License; the texts are beside the fonts.

- **Magisk** and **BusyBox** (inside Polyorama Setup): [Magisk](https://github.com/topjohnwu/Magisk/tree/v30.7) 30.7, GPL-3.0; its BusyBox, GPL-2.0, [source](https://github.com/topjohnwu/ndk-busybox). Both unchanged.
