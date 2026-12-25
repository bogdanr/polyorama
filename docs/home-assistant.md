# Home Assistant

Polyorama ships a custom integration, installed through HACS — no MQTT broker, no YAML, no add-on.

1. **HACS → Integrations → ⋮ → Custom repositories**, add `https://github.com/bogdanr/polyorama` as an *Integration*.
2. Download **Polyorama**, restart Home Assistant.
3. The projectors are discovered by themselves over zeroconf (`_polyorama._tcp`). Confirm, then type the 6-digit code shown on that wall (or the PIN if the lamp is off).

One config entry covers the whole cluster: adding any one projector adds all of them, and projectors that join later appear by themselves. Home Assistant talks to one projector and, if it stops answering, moves to the next one of the cluster; only the entities of a projector that is really off become unavailable. Address changes (DHCP) are followed automatically. Commands for a projector go through the one Home Assistant is talking to. Older setups with one entry per projector are merged into one entry on upgrade, keeping their entity ids and history.

Each projector becomes a device with:

- a **power** switch (lamp on / lamp off, through the agent's safety rules);
- **lamp** and **overheating** binary sensors;
- sensors for temperature (the hotter of CPU and GPU), CPU and memory usage, free storage, Wi-Fi signal, fan, last boot, temperature alarm, and lifetime counters (lamp hours, lamp starts, wake-ups, boots, highest temperature);
- **temperature warning / critical** thresholds as numbers;
- a **remote key** event entity, so automations can trigger on a key press on a given wall;
- an **Identify** button (shows the wall's number and colour);
- a **light** entity (colour, brightness, shape and a scene-as-light content), so the projector is an ordinary light fixture in Home Assistant;
- its **per-projector settings** as configuration entities (picture, projection, auto keystone, wall position, threshold overrides…), plus a **Keystone menu** button that opens the projector's keystone screen on its wall.

The **cluster-wide settings** (time zone, language, display mode, idle behaviour…) are configuration entities of the cluster device. A **cluster device** also adds group buttons (Wake all, Standby all, Identify all), a preset select, a **light** entity for the whole cluster, a **Light content** select (which scene-as-light plays) and a **Light shape** select. Four ready-made blueprints are included under `blueprints/automation/polyorama/`: motion runs a preset, motion turns the light on (a shaped, faded light fixture), temperature alert, and offline alert.

The light's defaults (colour, brightness, shape, fade, and what a bare `light.turn_on` does) live in the integration's **Configure** options, so an automation that only calls `light.turn_on` still looks good.
