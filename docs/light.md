# The lamp and the light

## Lamp off when nobody is there

The light source wears with every hour it burns, so a wall turns its lamp off when nobody uses it and back on the moment someone does. Android keeps running while the lamp is off, so whatever was on the wall (Plex paused, a scene, the launcher) is still there when the lamp comes back, about a quarter of a second later.

- **Off.** After *lamp off after idle* minutes (cluster setting, default 10, 0 = never) with no remote key, no command (web UI, Home Assistant, API), nobody seen by any Kinect and nothing playing. A film in Plex or YouTube keeps the lamp on until it stops. **Standby** in the menu, the web UI and Home Assistant is the same lamp-off.
- **On.** Any key on the remote, a command, or someone entering the room. *When someone enters* (cluster setting) is `resume` by default (the lamp comes back with what was there), `light` (the walls turn on as lights) or `off` (Home Assistant decides, from the room presence sensor or its own sensors). Right after someone turns the lamp off by hand, presence leaves it off for two minutes.
- **Kinects.** Works with none, one or several: the room counts as occupied when any Kinect of the cluster saw someone in the last 10 seconds. A Kinect that stops answering neither keeps the lamp on nor turns it off.
- **Heat.** The fan stops with the lamp. If the chip reaches 80 °C while the lamp is off, the lamp (and the fan) come back on.

`GET /api/lamp` (and the `lamp` part of `/api/status`) says whether the lamp is on, why, and how long until it turns off by itself.

## Light

**Show** is content you play; **Light** is the projector behaving like a lamp. They never mix: a show lives on the Show screen, the lamp lives in Home Assistant (and a discreet Light menu on the wall). A scene can *optionally* be used as a light — that is the only bridge.

A light has **on/off, colour, brightness, a shape and a transition**:

- **A room light first.** The default shape, **flood**, lights the whole picture at full with only a soft band at its edges: the most light the projectors can put on the walls. Other shapes (a feathered wash, a panel, animated ones such as aurora, fire or stained glass) are generated on the GPU and span every wall of the room; a contributed shape can also be a small alpha image. The entrance is a fade or a **sweep** across the whole room, wall after wall.
- **A scene can be a light.** Sun, Planets and a warm wash are tagged *light-capable*, so `light.turn_on` can play them — the same object, two entry points.
- **One scene spans every wall.** There are no per-wall roles: a scene renders one shared world across however many projectors there are, using each wall's index and the total count. Adding a projector extends the world.
- **A fade of 0–5 s** wraps light on/off and scene changes, so entering a room can fade in or sweep across every wall rather than a hard switch.
- **Configurable from both sides.** Home Assistant is the primary control; the wall's own Light menu writes the *same* state through the *same* endpoint, so the two can never disagree.
