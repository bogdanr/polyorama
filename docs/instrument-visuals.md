# Instrument visuals

## Instrument signal atlas

Instrument projections show the selected track as a vector signal path: sources, envelope/filter,
then effects/output. Three visual walls divide these compositions; extra walls show the native
output travelling through the room. A single wall follows the sound section being edited; Up
cycles its views, V/Menu switches between instrument controls and visualization. Visual layout
leaves audio speaker assignments unchanged. Native observations use the existing synth instance.
FM diagrams read AMY’s operator routing and authored breakpoints; sample hits retain their ROM
identity and playback rate. Unsupported per-patch envelope/filter controls are not invented.
The old instrument light renderer has been removed.

Projectors render with native Android Canvas, without a WebView or a second audio engine.
`:musicviz:signalAtlas` generates the shared preset catalog and the offline browser bundle from
pinned AMY metadata and the browser drawing sources; generated assets stay in the configured
build directory. A visual-only wall observes the synthesis owner asynchronously; unavailable
observations expire instead of inventing a waveform. Output meters report native RMS levels. A 64-point native trace is not
used to infer a spectrum or true peak. The browser study can measure its own full-resolution FFT.

Visual state is prepared on a background worker; the UI draws at a bounded 20 fps (15 when
thermal policy reduces it); lamp-off walls stop drawing. A dark, stopped instrument releases
its audio instance after a continuously quiet idle interval and resumes it for keys, playback or
lamp-on. The render thread tracks effect-tail energy independently of UI polling. Immutable song and pattern wire data is reused, and HTTP encoding
runs outside the instrument lock. Vector paths use hardware Canvas; a bounded text bitmap cache
avoids the projector glyph atlas. `GET /api/instrument/preview?light=perf` reports local frame
rate, draw time and state-preparation time. `GET /api/audio` reports synth load, queue drops,
underruns and latency estimates. These estimates exclude physical MIDI and acoustic measurement;
AAudio underrun counters are per stream and can reset when a stream reopens.

Audio observations use bounded, one-way atomic snapshots: the render thread never waits for a
visual reader. RMS work is distributed across audio blocks, with only display points retained.
Snapshot boxing and phone JSON encoding run outside the music-state lock; sequencer workers
have higher OS scheduling priority than visual-state workers. This reduces contention but is
not a substitute for measuring audio underruns on the target hardware.

On the phone, Source / Shaping / Effects select the three stages directly. Spectacle fits the
complete stage into the viewport and suppresses technical annotations and construction grids;
Explore retains the guides and allows vertical portrait scrolling for larger diagrams. Both
modes use the same real sound observations. Closing the visual view stops its rendering loop,
and hidden instrument controls do not animate behind it.

Debug builds expose `POST /api/dev/synth-mute` (`on=1` / `on=0`) for silent real-time checks.
It gates final PCM and routed stems after rendering, preserving synthesis clocks and analysis
taps. Release held notes, stop transport and let effect tails decay before restoring output.

## Browser signal atlas (experimental)

Run `python3 -B android/web-preview/study.py` and open `http://localhost:8481/light-study/`.
The server reads live sources under `android/musicviz/src/main/assets/light-study/`; edit and
reload. No APK build is needed. The three vector compositions show sources and harmonics,
envelope and filter, then drive, chorus, delay, reverb and output. All three remain on the page.
Matching A/B ports and a shared-clock animated signal path connect them in the actual AMY order.
**Three walls** shows the compositions side by side with their signal paths aligned.

Drums, Bass, Chords and Lead select the track to inspect; selection leaves the mix playing.
Press **Play** to run all four through the existing AMY engine with monitoring muted. Enable
**Sound** explicitly to listen. The note buttons, Space key and optional Web MIDI play the selected
track. Separate Mute buttons change the mix. Reset restores sound parameters while preserving
notes; Undo restores the previous parameters. Drag the cutoff/resonance point, envelope points
or delay diagram, or use the accessible parameter sliders below each composition.

Source descriptions and drum profiles are read from the pinned AMY preset and sample ROM.
The study uses patches 258, 4, 0 and 7, with one bass/lead voice and three chord voices. It does
not yet read a running room session or cover other presets. Source geometry and filter/envelope
curves are labelled models; the spectrum, waveform and levels are measured from each real
post-FX bus using browser analysers. The source spectrum remains a preset model before processing;
the measured spectrum appears at the output. Every slider has an explanatory graphic and a short
causal hint; recent settings appear as comparison traces where applicable. Delay uses a fixed
two-second timing model with normalized input and relative repeat levels. Bypassed timing
previews stay grey. Reverb geometry is an explanatory diffusion model; wet level changes the
strength of reflections, keeping room size fixed. These are distinct from sample-exact internal signal taps.

With the project's Emscripten toolchain configured, build the existing AMY engine with
`SYNTH_ONLY=1 HY300_BUILD_TAG=light-study android/web-preview/build.sh`.
The server's `--engine` option can point to another build output directory. Browser audio/MIDI
requires localhost or HTTPS; `--bind 0.0.0.0` exposes the visual page on the LAN. `?screen=1`,
`?screen=2` or `?screen=3` shows a single composition; `&part=0` through `&part=3` selects the
initial track. `&presentation=1` hides the controls (Escape restores them). These views are local
previews; they do not synchronize separate projectors. This prototype is separate from the
installed phone/projector instrument.
