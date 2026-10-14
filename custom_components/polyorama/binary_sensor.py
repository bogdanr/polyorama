"""Binary sensors: lamp on, overheating."""

from __future__ import annotations

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry
from .entity import PolyoramaEntity, add_dynamic, per_member


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    add_dynamic(entry, async_add_entities, per_member(
        lambda c, uid: [LampSensor(c, uid, "lamp"), OverheatSensor(c, uid, "overheat"), KinectPresenceSensor(c, uid, "kinect_presence")]
    ))


class LampSensor(PolyoramaEntity, BinarySensorEntity):
    _attr_translation_key = "lamp"
    _attr_device_class = BinarySensorDeviceClass.LIGHT

    @property
    def is_on(self) -> bool | None:
        return (self.telemetry.get("power") or {}).get("lamp_on")


class OverheatSensor(PolyoramaEntity, BinarySensorEntity):
    """On while the agent's temperature alarm is at warn or critical."""

    _attr_translation_key = "overheat"
    _attr_device_class = BinarySensorDeviceClass.HEAT

    @property
    def is_on(self) -> bool | None:
        level = (self.telemetry.get("alarm") or {}).get("level")
        return None if level is None else level != "ok"

    @property
    def extra_state_attributes(self) -> dict[str, object]:
        alarm = self.telemetry.get("alarm") or {}
        return {k: alarm.get(k) for k in ("level", "warn_c", "crit_c")}


class KinectPresenceSensor(PolyoramaEntity, BinarySensorEntity):
    """Someone in front of this unit's Kinect (setting `kinect_presence` on the Kinect page)."""

    _attr_translation_key = "kinect_presence"
    _attr_device_class = BinarySensorDeviceClass.OCCUPANCY

    @property
    def _presence(self) -> dict | None:
        return (self.member.get("kinect") or {}).get("presence")

    @property
    def available(self) -> bool:
        return super().available and self._presence is not None

    @property
    def is_on(self) -> bool | None:
        p = self._presence
        return None if p is None else bool(p.get("present"))

    @property
    def extra_state_attributes(self) -> dict | None:
        p = self._presence
        return None if p is None else {"count": int(p.get("count") or 0)}
