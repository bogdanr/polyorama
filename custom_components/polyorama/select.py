"""Selects: the preset select on the cluster device (H6) and the registry's choice settings
(display mode, idle walls, picture mode, projection, ...).

The preset select's state is the last preset that ran (from the `preset` event), so automations can
also trigger on it. Its options follow the cluster's preset list.

The light selects (plan light-fixtures v3) pick the shared lamp's mask (shape) and its content (a
plain shaped light, or a light-capable scene as a light); on the cluster device, since every wall
renders the same light.
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.select import SelectEntity
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry, PolyoramaCoordinator
from .entity import ClusterEntity, add_dynamic
from .setting import SettingMixin, setting_entities

PLAIN_LIGHT = "Plain light"


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    c = entry.runtime_data
    if c.cluster_id:
        async_add_entities([PresetSelect(c), LightContentSelect(c), MaskSelect(c)])
    add_dynamic(entry, async_add_entities, setting_entities({"enum"}, SettingSelect))


class PresetSelect(ClusterEntity, SelectEntity):
    _attr_translation_key = "preset"

    def __init__(self, coordinator: PolyoramaCoordinator) -> None:
        super().__init__(coordinator, "preset")

    @property
    def options(self) -> list[str]:
        return [str(p.get("name") or p.get("id")) for p in self.presets]

    @property
    def current_option(self) -> str | None:
        last = self.coordinator.last_preset
        return last if last in self.options else None

    async def async_select_option(self, option: str) -> None:
        preset = next((p for p in self.presets if str(p.get("name") or p.get("id")) == option), None)
        if preset is None:
            raise HomeAssistantError(f"no preset '{option}'")
        await self.cluster_call("POST", "/api/presets/run", {"id": str(preset["id"])})
        self.coordinator.last_preset = option
        self.async_write_ha_state()


class SettingSelect(SettingMixin, SelectEntity):
    @property
    def options(self) -> list[str]:
        return [str(o) for o in self.defn.get("options") or []]

    @property
    def current_option(self) -> str | None:
        v = self.setting_value
        return v if v in self.options else None

    async def async_select_option(self, option: str) -> None:
        await self.set_setting(option)


class _LightSelect(ClusterEntity, SelectEntity):
    """Shared plumbing: read the lamp state and write one field through /api/light."""

    @property
    def _light(self) -> dict[str, Any]:
        return (self.coordinator.data or {}).get("light") or {}

    @property
    def available(self) -> bool:
        return super().available and bool(self._light)

    async def _set(self, **fields: object) -> None:
        await self._call(self.coordinator.set_light(fields))


class LightContentSelect(_LightSelect):
    """What the lamp plays: a plain shaped light, or a light-capable scene (the bridge)."""

    _attr_translation_key = "light_content"

    def __init__(self, coordinator: PolyoramaCoordinator) -> None:
        super().__init__(coordinator, "light_content")

    @property
    def options(self) -> list[str]:
        return [PLAIN_LIGHT, *[str(s) for s in (self._light.get("scenes") or [])]]

    @property
    def current_option(self) -> str | None:
        return str(self._light.get("content") or "") or PLAIN_LIGHT

    async def async_select_option(self, option: str) -> None:
        await self._set(content="" if option == PLAIN_LIGHT else option)


class MaskSelect(_LightSelect):
    """The lamp's shape: the mask the light is rendered through (never a bare rectangle)."""

    _attr_translation_key = "mask"

    def __init__(self, coordinator: PolyoramaCoordinator) -> None:
        super().__init__(coordinator, "mask")

    @property
    def options(self) -> list[str]:
        return [str(m.get("id")) for m in (self._light.get("masks") or [])]

    @property
    def current_option(self) -> str | None:
        mask = str(self._light.get("mask") or "")
        return mask if mask in self.options else None

    async def async_select_option(self, option: str) -> None:
        await self._set(mask=option)
