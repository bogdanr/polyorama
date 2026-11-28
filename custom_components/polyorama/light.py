"""The projector as a lamp (plan light-fixtures v3).

Two domains, one renderer: **Show** is content you play; **Light** is the projector behaving like
a lamp. This platform is the lamp: on/off, colour, brightness and a **shape/mask** (never a bare
rectangle). A light-capable scene (Sun, Planets…) can be chosen as the light's *content*, so
`light.turn_on` plays it — the bridge between the two domains.

The lamp state is replicated across the cluster (one shared `LightState`), so a per-wall light and
the cluster light reflect the same lamp; both write it through the one `/api/light` endpoint, as
does the web UI and the on-wall menu. The real lamp stays behind the agent's guard.

Cluster entry (cluster plan C7): the state is read from the active node and written through it
(`/api/light` on any member reaches all walls); a projector's light is available while that
member is online. "Off = standby" puts only that projector (or, for the cluster light, every
projector) in standby.
"""

from __future__ import annotations

import asyncio
from typing import Any

from homeassistant.components.light import (
    ATTR_BRIGHTNESS,
    ATTR_COLOR_TEMP_KELVIN,
    ATTR_EFFECT,
    ATTR_FLASH,
    ATTR_RGB_COLOR,
    ATTR_TRANSITION,
    FLASH_LONG,
    ColorMode,
    LightEntity,
    LightEntityFeature,
)
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import (
    CONF_LIGHT_BRIGHTNESS,
    CONF_LIGHT_CONTENT,
    CONF_LIGHT_FADE,
    CONF_LIGHT_MASK,
    CONF_LIGHT_OFF_BEHAVIOR,
    CONF_LIGHT_ON_BEHAVIOR,
    CONF_LIGHT_RGB,
    CONF_LIGHT_TEMP,
    CONF_LIGHT_TRANSITION,
    DEFAULT_LIGHT_BRIGHTNESS,
    DEFAULT_LIGHT_FADE_MS,
    DEFAULT_LIGHT_MASK,
    DEFAULT_LIGHT_RGB,
    DEFAULT_LIGHT_TRANSITION,
    MAX_FADE_MS,
    OLD_LIGHT_RGB,
)
from .coordinator import PolyoramaConfigEntry, PolyoramaCoordinator
from .entity import ClusterEntity, PolyoramaEntity, add_dynamic, per_member

# Custom service-data keys (light.turn_on passes unknown keys through to async_turn_on).
ATTR_MASK = "mask"
ATTR_CONTENT = "content"
ATTR_FADE_MS = "fade_ms"

# Flash (light.turn_on flash: short | long): full white light for this long, then the light as it was.
FLASH_SHORT_S = 0.4
FLASH_LONG_S = 2.0


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    coordinator = entry.runtime_data
    if coordinator.cluster_id:
        async_add_entities([ClusterLight(coordinator)])
    add_dynamic(entry, async_add_entities, per_member(lambda c, uid: [PolyoramaLight(c, uid, "light")]))


class _LampMixin:
    """The shared lamp: state from the coordinator, writes through /api/light. Goes first in the
    bases, so [available] adds "the agent has a lamp" to the member's/cluster's own check."""

    coordinator: PolyoramaCoordinator

    _attr_translation_key = "light"
    # HA converts hs/xy/white requests to RGB itself, so the colour wheel and scenes all work.
    _attr_supported_color_modes = {ColorMode.RGB, ColorMode.COLOR_TEMP}
    _attr_min_color_temp_kelvin = 2000
    _attr_max_color_temp_kelvin = 6500
    # Without TRANSITION Home Assistant drops `transition` before it reaches us (and hides it in the
    # UI); EFFECT = the light's shape (Flood, the animated shapes) or a scene as light (Sun, Moon).
    _attr_supported_features = LightEntityFeature.TRANSITION | LightEntityFeature.EFFECT | LightEntityFeature.FLASH

    @property
    def _light(self) -> dict[str, Any]:
        return (self.coordinator.data or {}).get("light") or {}

    @property
    def available(self) -> bool:
        return super().available and bool(self._light)

    async def _standby(self) -> None:
        raise NotImplementedError

    @property
    def is_on(self) -> bool | None:
        return bool(self._light.get("on"))

    @property
    def color_mode(self) -> ColorMode | None:
        if not self._light:
            return None
        return ColorMode.COLOR_TEMP if int(self._light.get("color_temp_k") or 0) > 0 else ColorMode.RGB

    @property
    def brightness(self) -> int | None:
        return self._light.get("brightness")

    @property
    def rgb_color(self) -> tuple[int, int, int] | None:
        rgb = int(self._light.get("rgb") or 0)
        return ((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF)

    @property
    def color_temp_kelvin(self) -> int | None:
        temp = int(self._light.get("color_temp_k") or 0)
        return temp or None

    def _effects(self) -> dict[str, tuple[str, str]]:
        """Effect name -> ("mask" | "content", id): the agent's masks, then its light-capable scenes."""
        out: dict[str, tuple[str, str]] = {}
        for m in self._light.get("masks") or [{"id": DEFAULT_LIGHT_MASK, "name": "Flood"}]:
            out[str(m.get("name") or m.get("id"))] = ("mask", str(m.get("id")))
        for scene in self._light.get("scenes") or []:
            name = str(scene).replace("_", " ").capitalize()
            out.setdefault(name, ("content", str(scene)))
        return out

    @property
    def effect_list(self) -> list[str] | None:
        return list(self._effects())

    @property
    def effect(self) -> str | None:
        content = self._light.get("content") or ""
        want = ("content", content) if content else ("mask", str(self._light.get("mask") or ""))
        return next((name for name, v in self._effects().items() if v == want), None)

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {
            "mask": self._light.get("mask"),
            "content": self._light.get("content") or "",
            "fade_ms": self._light.get("fade_ms"),
            "transition": self._light.get("transition"),
        }

    def _options(self) -> dict[str, Any]:
        opts = dict(self.coordinator.config_entry.options)
        # The old default lamp kept in the options (an amber glow at 200, 2026-11-28 retired): today's
        # default, the whole wall in white at full. Anything the owner picked stays.
        if (
            opts.get(CONF_LIGHT_MASK) == "glow"
            and int(opts.get(CONF_LIGHT_BRIGHTNESS, 200)) == 200
            and self._rgb_int(opts.get(CONF_LIGHT_RGB, OLD_LIGHT_RGB), OLD_LIGHT_RGB) == OLD_LIGHT_RGB
            and not int(opts.get(CONF_LIGHT_TEMP, 0) or 0)
        ):
            for key in (CONF_LIGHT_MASK, CONF_LIGHT_BRIGHTNESS, CONF_LIGHT_RGB):
                opts.pop(key, None)
        return opts

    @staticmethod
    def _rgb_int(value: Any, fallback: int) -> int:
        """Options may hold an int (0xRRGGBB) or an (r, g, b) sequence from a colour selector."""
        if isinstance(value, (list, tuple)) and len(value) == 3:
            r, g, b = (int(v) for v in value)
            return (r << 16) | (g << 8) | b
        try:
            return int(value) & 0xFFFFFF
        except (TypeError, ValueError):
            return fallback

    async def async_turn_on(self, **kwargs: Any) -> None:
        """Turn the lamp on. A bare call uses the configured defaults (and looks good)."""
        opts = self._options()
        fields: dict[str, Any] = {"on": True}

        if ATTR_BRIGHTNESS in kwargs:
            fields["brightness"] = int(kwargs[ATTR_BRIGHTNESS])
        else:
            fields["brightness"] = int(opts.get(CONF_LIGHT_BRIGHTNESS, DEFAULT_LIGHT_BRIGHTNESS))

        if ATTR_COLOR_TEMP_KELVIN in kwargs:
            fields["temp"] = int(kwargs[ATTR_COLOR_TEMP_KELVIN])
        elif ATTR_RGB_COLOR in kwargs:
            r, g, b = kwargs[ATTR_RGB_COLOR]
            fields["rgb"] = (int(r) << 16) | (int(g) << 8) | int(b)
            fields["temp"] = 0  # RGB mode: the agent uses rgb when the white point is 0
        else:
            temp = int(opts.get(CONF_LIGHT_TEMP, 0) or 0)
            fields["temp"] = temp
            if temp == 0:
                fields["rgb"] = self._rgb_int(opts.get(CONF_LIGHT_RGB), DEFAULT_LIGHT_RGB)

        fields["mask"] = str(kwargs.get(ATTR_MASK) or opts.get(CONF_LIGHT_MASK, DEFAULT_LIGHT_MASK))

        # On behavior: the plain shaped light, or the chosen scene-as-light.
        content = kwargs.get(ATTR_CONTENT)
        if content is None:
            on_behavior = opts.get(CONF_LIGHT_ON_BEHAVIOR, "light")
            content = opts.get(CONF_LIGHT_CONTENT, "") if on_behavior == "content" else ""
        fields["content"] = str(content or "")

        # An effect picks the shape, or a scene as the light (and wins over the options above).
        if ATTR_EFFECT in kwargs:
            kind, ident = self._effects().get(str(kwargs[ATTR_EFFECT]), (None, None))
            if kind == "mask":
                fields["mask"] = ident
                fields["content"] = ""
            elif kind == "content":
                fields["content"] = ident

        # Fade: an explicit fade_ms, else HA's transition (seconds), else the option.
        if ATTR_FADE_MS in kwargs:
            fade = int(kwargs[ATTR_FADE_MS])
        elif ATTR_TRANSITION in kwargs:
            fade = int(float(kwargs[ATTR_TRANSITION]) * 1000)
        else:
            fade = int(opts.get(CONF_LIGHT_FADE, DEFAULT_LIGHT_FADE_MS))
        fields["fade"] = max(0, min(MAX_FADE_MS, fade))
        fields["transition"] = str(
            kwargs.get("transition_name") or opts.get(CONF_LIGHT_TRANSITION, DEFAULT_LIGHT_TRANSITION)
        )

        if ATTR_FLASH in kwargs:
            # A bare flash gives back the light exactly as it was; with other values, those.
            asked = (ATTR_BRIGHTNESS, ATTR_RGB_COLOR, ATTR_COLOR_TEMP_KELVIN, ATTR_EFFECT, ATTR_MASK, ATTR_CONTENT)
            after = fields if any(k in kwargs for k in asked) else self._as_it_is()
            await self._flash(kwargs[ATTR_FLASH], after)
            return
        await self._call(self.coordinator.set_light(fields))

    def _as_it_is(self) -> dict[str, Any]:
        l = self._light
        return {"on": True, "brightness": l.get("brightness"), "rgb": l.get("rgb"), "temp": l.get("color_temp_k"),
                "mask": l.get("mask"), "content": l.get("content") or ""}

    async def _flash(self, kind: str, after: dict[str, Any]) -> None:
        """Full white for a moment, then [after]. Only on a lit lamp: from off, a flash would wake
        every projector and put them back in standby a second later (seconds each, hard on the lamp)."""
        if not self.is_on:
            return
        await self._call(self.coordinator.set_light(
            {"on": True, "brightness": 255, "temp": 0, "rgb": 0xFFFFFF, "fade": 0, "transition": "fade",
             "mask": after.get("mask"), "content": ""}
        ))
        await asyncio.sleep(FLASH_LONG_S if kind == FLASH_LONG else FLASH_SHORT_S)
        back = dict(after)
        back["fade"] = 0
        await self._call(self.coordinator.set_light(back))

    async def async_turn_off(self, **kwargs: Any) -> None:
        """Turn the lamp off: a dark wall, or standby (lamp off) if configured so."""
        if self._options().get(CONF_LIGHT_OFF_BEHAVIOR, "black") == "standby":
            await self._standby()
        else:
            fade = kwargs.get(ATTR_FADE_MS)
            if fade is None and ATTR_TRANSITION in kwargs:
                fade = int(float(kwargs[ATTR_TRANSITION]) * 1000)
            fields: dict[str, Any] = {"on": False}
            if fade is not None:
                fields["fade"] = max(0, min(MAX_FADE_MS, int(fade)))
            await self._call(self.coordinator.set_light(fields))


class PolyoramaLight(_LampMixin, PolyoramaEntity, LightEntity):
    """One wall's view of the lamp (the same shared state; kept for its entity id and history)."""

    _attr_translation_key = "light"

    async def _standby(self) -> None:
        await self.unit_call("POST", "/api/power", {"state": "standby"})


class ClusterLight(_LampMixin, ClusterEntity, LightEntity):
    """The cluster as one lamp (the light state is shared by every wall)."""

    _attr_translation_key = "cluster_light"

    def __init__(self, coordinator: PolyoramaCoordinator) -> None:
        super().__init__(coordinator, "cluster_light")

    async def _standby(self) -> None:
        await self.cluster_call("POST", "/api/cluster", {"action": "standby"})
