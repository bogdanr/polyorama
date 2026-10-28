"""The Kinect as a camera (plan kinect-nvr-camera 3.4).

One camera entity per projector that has a Kinect and `kinect_camera` on. It carries the RTSP
stream the NVR records, so Home Assistant can show the same picture without a second connection
type. Motion, people and fall detection are separate entities (binary_sensor, sensor, event): they
come from depth on the unit, not from this picture, so they keep working with the lamp off.

The stream needs a credential. The integration uses the token it already holds (a paired token is
accepted by the RTSP server as the password), so nothing extra is stored and unpairing the
integration also ends the stream.
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.camera import Camera, CameraEntityFeature
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .entity import PolyoramaEntity, add_dynamic, per_member

RTSP_PORT = 8554


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    add_dynamic(entry, async_add_entities, per_member(
        lambda c, uid: [KinectCamera(c, uid, "kinect_camera")]
    ))


class KinectCamera(PolyoramaEntity, Camera):
    """Live view of the unit's Kinect (colour by day, infrared in the dark)."""

    _attr_translation_key = "kinect_camera"
    _attr_supported_features = CameraEntityFeature.STREAM

    def __init__(self, coordinator, unit_id: str, key: str) -> None:
        PolyoramaEntity.__init__(self, coordinator, unit_id, key)
        Camera.__init__(self)

    @property
    def _kinect(self) -> dict[str, Any]:
        return self.member.get("kinect") or {}

    @property
    def available(self) -> bool:
        # Only units that have a camera and were switched on (setting `kinect_camera`).
        return super().available and bool(self._kinect.get("camera"))

    @property
    def is_streaming(self) -> bool:
        return bool((self._kinect.get("rtsp") or {}).get("clients"))

    @property
    def stream_source(self) -> str | None:
        addr = self.member.get("addr")
        if not addr:
            return None
        token = self.coordinator.api.token
        auth = f"camera:{token}@" if token else ""
        return f"rtsp://{auth}{addr}:{RTSP_PORT}/kinect"

    async def async_camera_image(
        self, width: int | None = None, height: int | None = None
    ) -> bytes | None:
        """One JPEG for the dashboard tile (the stream itself is RTSP)."""
        try:
            return await self.coordinator.call_bytes(
                "/api/kinect/snapshot.jpg", unit=self.unit_id
            )
        except Exception:  # noqa: BLE001 - a missing still must not break the entity
            return None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        k = self._kinect
        rtsp = k.get("rtsp") or {}
        h264 = k.get("h264") or {}
        return {
            "open_mode": k.get("open_mode"),
            "stream_clients": int(rtsp.get("clients") or 0),
            "stream_fps": h264.get("fps"),
            "stream_kbps": h264.get("kbps"),
            "encoder": h264.get("encoder"),
            "motion": bool((k.get("motion") or {}).get("on")),
            "people": int((k.get("people") or {}).get("count") or 0),
        }
