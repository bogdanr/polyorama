"""Binary sensors: lamp on, overheating, presence, connected."""

from __future__ import annotations

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.const import EntityCategory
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
        lambda c, uid: [LampSensor(c, uid, "lamp"), OverheatSensor(c, uid, "overheat"), KinectPresenceSensor(c, uid, "kinect_presence"),
                         KinectMotionSensor(c, uid, "kinect_motion"),
                         KinectNvrSensor(c, uid, "kinect_nvr"),
                         ConnectedSensor(c, uid, "connected")]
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


class ConnectedSensor(PolyoramaEntity, BinarySensorEntity):
    """This wall reachable by the cluster (plan connection-diagnostics 4.3).

    Unlike the other entities it stays available while the wall is offline (it says "off" then,
    instead of going unavailable), so automations can trigger on a drop. Attributes: what the wall
    last said about its own link, and how the walls that still answer see it.
    """

    _attr_translation_key = "connected"
    _attr_device_class = BinarySensorDeviceClass.CONNECTIVITY
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    @property
    def available(self) -> bool:
        return self.coordinator.last_update_success and bool(self.member)

    @property
    def is_on(self) -> bool:
        return self.coordinator.online(self.unit_id)

    @property
    def extra_state_attributes(self) -> dict[str, object]:
        n = self.coordinator.net(self.unit_id)
        link = n.get("link") or {}
        router = n.get("router") or {}
        attrs: dict[str, object] = {
            "diagnosis": n.get("self"),
            "problem": (n.get("problem") or {}).get("kind"),
            "rssi_dbm": link.get("rssi_dbm"),
            "band": link.get("band"),
            "bssid": link.get("bssid"),
            "router_rtt_ms": router.get("rtt_ms"),
            "router_loss_pct": router.get("loss_pct"),
            "walls_reached": n.get("walls_reached"),
            "walls_other": n.get("walls_other"),
        }
        c = n.get("counters") or {}
        attrs.update({f"count_{k}": c.get(k) for k in ("link_drops", "peer_drops", "blips", "cmd_fail")})
        seen = self.coordinator.seen_by_others(self.unit_id)
        if seen:
            attrs.update({
                "seen_by": seen.get("by"),
                "seen_state": seen.get("state"),
                "seen_for_s": seen.get("for_s"),
                "seen_rtt_ms": seen.get("rtt_ms"),
                "seen_loss_pct": seen.get("loss_pct"),
            })
        return attrs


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


class KinectMotionSensor(PolyoramaEntity, BinarySensorEntity):
    """Depth motion in front of this unit's Kinect (plan kinect-nvr-camera 3.1).

    Measured from the depth grid, so projector light and darkness change nothing. This is the
    same signal the agent forwards to an NVR, and it works whether or not one is configured.
    """

    _attr_translation_key = "kinect_motion"
    _attr_device_class = BinarySensorDeviceClass.MOTION

    @property
    def _motion(self) -> dict | None:
        return (self.member.get("kinect") or {}).get("motion")

    @property
    def available(self) -> bool:
        return super().available and self._motion is not None

    @property
    def is_on(self) -> bool | None:
        m = self._motion
        return None if m is None else bool(m.get("on"))

    @property
    def extra_state_attributes(self) -> dict | None:
        m = self._motion
        return None if m is None else {"cells": m.get("cells")}


class KinectNvrSensor(PolyoramaEntity, BinarySensorEntity):
    """The NVR (Frigate) is reachable and events are getting through (plan kinect-nvr-camera 3.4).

    Nothing is recorded continuously, so a bridge that silently stops sending means lost
    footage with no way to recover it. On = the last event POST succeeded within 2 minutes.
    Unavailable while no `frigate_url` is set, so an unused camera does not look broken.
    """

    _attr_translation_key = "kinect_nvr"
    _attr_device_class = BinarySensorDeviceClass.CONNECTIVITY

    @property
    def _nvr(self) -> dict | None:
        return (self.member.get("kinect") or {}).get("frigate")

    @property
    def available(self) -> bool:
        n = self._nvr
        return super().available and bool(n and n.get("configured"))

    @property
    def is_on(self) -> bool | None:
        n = self._nvr
        if not n or not n.get("configured"):
            return None
        age = n.get("last_ok_ms")
        return bool(n.get("ok")) and isinstance(age, (int, float)) and 0 <= age < 120_000

    @property
    def extra_state_attributes(self) -> dict | None:
        n = self._nvr
        if not n:
            return None
        return {
            "camera": n.get("camera"),
            "sent": n.get("sent"),
            "failed": n.get("failed"),
            "last_ok_ms": n.get("last_ok_ms"),
            "last_error": n.get("last_error"),
        }
