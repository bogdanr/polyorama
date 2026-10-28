"""Remote keys pressed on a wall, as an event entity per projector (usable as an automation trigger)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.event import EventEntity
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import KEY_EVENT_TYPES
from .coordinator import PolyoramaConfigEntry
from .entity import PolyoramaEntity, add_dynamic, per_member


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    add_dynamic(entry, async_add_entities, per_member(
        lambda c, uid: [RemoteKeyEvent(c, uid, "remote_key"), KinectFallEvent(c, uid, "kinect_fall")]
    ))


class RemoteKeyEvent(PolyoramaEntity, EventEntity):
    _attr_translation_key = "remote_key"
    _attr_event_types = KEY_EVENT_TYPES

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(self.coordinator.add_key_listener(self._on_key))

    @callback
    def _on_key(self, unit: str, key: str, data: dict[str, Any]) -> None:
        if unit != self.unit_id:
            return
        event_type = key if key in KEY_EVENT_TYPES else "other"
        self._trigger_event(event_type, {"key": key, "code": data.get("code")})
        self.async_write_ha_state()


class KinectFallEvent(PolyoramaEntity, EventEntity):
    """A person who was standing and went down to the floor and stayed there.

    Posture comes from the Kinect body pipeline, so sitting, kneeling, crouching and lying on a
    sofa never fire (plan kinect-nvr-camera 3.2). The event is raised on the unit, so it arrives
    whether or not an NVR is configured.
    """

    _attr_translation_key = "kinect_fall"
    _attr_event_types = ["fall"]

    async def async_added_to_hass(self) -> None:
        await super().async_added_to_hass()
        self.async_on_remove(self.coordinator.add_kinect_listener(self._on_kinect))

    @callback
    def _on_kinect(self, unit: str, event: str, data: dict[str, Any]) -> None:
        if unit != self.unit_id or event != "kinect_fall" or not data.get("on"):
            return
        self._trigger_event("fall", {"person": data.get("person")})
        self.async_write_ha_state()
