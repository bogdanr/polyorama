"""Buttons. Per projector: identify, open the keystone screen on its wall. On the cluster device:
wake all, standby all, identify all, and one button per preset (H5, H6)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.button import ButtonDeviceClass, ButtonEntity
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry, PolyoramaCoordinator
from .entity import ClusterEntity, PolyoramaEntity, add_dynamic, per_member

CLUSTER_ACTIONS = ("wake", "standby", "identify")


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    c = entry.runtime_data

    def unit_buttons(c: PolyoramaCoordinator, uid: str) -> list[ButtonEntity]:
        out: list[ButtonEntity] = [IdentifyButton(c, uid, "identify")]
        if c.clustered:
            out.append(KeystoneButton(c, uid, "keystone_menu"))
        return out

    add_dynamic(entry, async_add_entities, per_member(unit_buttons))
    if not c.cluster_id:
        return
    async_add_entities([ClusterButton(c, action) for action in CLUSTER_ACTIONS])
    # Preset buttons follow the cluster's preset list (a removed preset's button becomes
    # unavailable and can be deleted in HA).
    add_dynamic(entry, async_add_entities, lambda c: (
        PresetButton(c, p)
        for p in ((c.data or {}).get("presets") or {}).get("presets") or []
        if p.get("id")
    ))


class IdentifyButton(PolyoramaEntity, ButtonEntity):
    """Big wall number and name on this wall for 6 s."""

    _attr_translation_key = "identify"
    _attr_device_class = ButtonDeviceClass.IDENTIFY

    async def async_press(self) -> None:
        await self.unit_call("POST", "/api/identify")


class KeystoneButton(PolyoramaEntity, ButtonEntity):
    """Opens the projector's own keystone screen on its wall (corners are set with the remote)."""

    _attr_translation_key = "keystone_menu"
    _attr_entity_category = EntityCategory.CONFIG

    async def async_press(self) -> None:
        body = await self.unit_call("POST", "/api/actions/run", {"id": "geometry", "target": "self"})
        _check(body)


class ClusterButton(ClusterEntity, ButtonEntity):
    """A group command: each wall applies it to itself (standby refused only where the guard reports a problem)."""

    def __init__(self, coordinator: PolyoramaCoordinator, action: str) -> None:
        super().__init__(coordinator, f"all_{action}")
        self._action = action
        self._attr_translation_key = f"all_{action}"
        if action == "identify":
            self._attr_device_class = ButtonDeviceClass.IDENTIFY

    async def async_press(self) -> None:
        _check(await self.cluster_call("POST", "/api/cluster", {"action": self._action}))


class PresetButton(ClusterEntity, ButtonEntity):
    """Run one named preset on every wall."""

    _attr_translation_key = "preset"

    def __init__(self, coordinator: PolyoramaCoordinator, preset: dict[str, Any]) -> None:
        self.preset_id = str(preset["id"])
        super().__init__(coordinator, f"preset_{self.preset_id}")
        self._attr_translation_placeholders = {"name": str(preset.get("name") or self.preset_id)}

    @property
    def available(self) -> bool:
        return super().available and any(p.get("id") == self.preset_id for p in self.presets)

    async def async_press(self) -> None:
        _check(await self.cluster_call("POST", "/api/presets/run", {"id": self.preset_id}))


def _check(body: Any) -> None:
    """A group call answers with one result per wall: an error if no wall did it."""
    if not isinstance(body, dict):
        return
    results = body.get("results") or []
    if results and not any(r.get("ok") for r in results):
        raise HomeAssistantError(
            "; ".join(f"{r.get('unit')}: {r.get('result')}" for r in results)
        )
    if body.get("ok") is False:
        raise HomeAssistantError(str(body.get("result") or body.get("error") or "refused"))

