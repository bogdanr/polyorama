"""Config entities built from the agent's settings registry (cluster plan C7.5).

`GET /api/settings` describes every setting (key, scope, type, range/options) with its value, so HA
needs no list of its own:

- scope `cluster`: one entity on the cluster device (set once, every projector follows);
- scope `inherit`: the cluster value on the cluster device, plus one entity per projector whose value
  is that projector's effective value; setting it there writes a per-projector override;
- scope `unit`: one entity per projector.

Per-projector writes go through the active node's relay (`/api/u/<unit_id>/api/settings`).
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from typing import Any

from homeassistant.const import EntityCategory
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity import Entity

from .const import SETTINGS_SKIPPED, SETTINGS_TRANSLATED
from .coordinator import PolyoramaCoordinator
from .entity import PolyoramaEntity, cluster_device_id

MODE_CLUSTER = "cluster"   # the cluster value (scope cluster / inherit), on the cluster device
MODE_UNIT = "unit"         # a per-projector setting
MODE_OVERRIDE = "override"  # a projector's own value of an inherit setting


def unit_key(d: dict[str, Any], mode: str) -> str:
    """Unique-id key. A projector's alarm thresholds keep the ids they had before clusters
    (`<unit_id>_alarm_warn_c`), so their history carries on."""
    key = str(d["key"])
    if mode == MODE_OVERRIDE and key.startswith("alarm_"):
        return key
    return f"set_{key}"


def setting_entities(
    types: set[str], cls: Callable[..., Entity]
) -> Callable[[PolyoramaCoordinator], Iterable[Entity]]:
    """For add_dynamic(): every registry setting of these [types] as a [cls] entity."""

    def make(c: PolyoramaCoordinator) -> Iterable[Entity]:
        if not c.clustered:
            return
        for d in c.cluster_settings():
            if d.get("type") in types and d.get("key") not in SETTINGS_SKIPPED and d.get("available") is not False:
                yield cls(c, "", d, MODE_CLUSTER)
        for uid in list(c.members()):
            for d in c.settings(uid):
                if d.get("type") not in types or d.get("key") in SETTINGS_SKIPPED:
                    continue
                # Camera-aware (CH1): a setting the projector's hardware can't serve (no Kinect, no camera)
                # gets no entity; agents from before it send no `available`.
                if d.get("available") is False:
                    continue
                if d.get("scope") == "unit":
                    yield cls(c, uid, d, MODE_UNIT)
                elif d.get("scope") == "inherit":
                    yield cls(c, uid, d, MODE_OVERRIDE)

    return make


class SettingMixin(PolyoramaEntity):
    """One registry setting; the definition is looked up again on every read (ranges, options)."""

    _attr_entity_category = EntityCategory.CONFIG

    def __init__(
        self, coordinator: PolyoramaCoordinator, unit_id: str, d: dict[str, Any], mode: str
    ) -> None:
        self.key = str(d["key"])
        self.setting_mode = mode
        super().__init__(coordinator, unit_id, unit_key(d, mode))
        if mode == MODE_CLUSTER:
            self._attr_unique_id = f"cluster_{coordinator.cluster_id}_set_{self.key}"
            self._attr_device_info = DeviceInfo(
                identifiers={cluster_device_id(str(coordinator.cluster_id))}
            )
        if self.key in SETTINGS_TRANSLATED:
            self._attr_translation_key = f"set_{self.key}"
        else:
            self._attr_name = self.key
        self._init_setting(d)

    def _init_setting(self, d: dict[str, Any]) -> None:
        """Hook for platforms (ranges, units)."""

    @property
    def defn(self) -> dict[str, Any]:
        src = (
            self.coordinator.cluster_settings()
            if self.setting_mode == MODE_CLUSTER
            else self.coordinator.settings(self.unit_id)
        )
        return next((d for d in src if d.get("key") == self.key), {})

    @property
    def available(self) -> bool:
        if self.setting_mode == MODE_CLUSTER:
            return self.coordinator.last_update_success and bool(self.defn)
        return super().available and bool(self.defn)

    @property
    def setting_value(self) -> str | None:
        d = self.defn
        v = d.get("cluster_value") if self.setting_mode == MODE_CLUSTER and d.get("scope") == "inherit" else d.get("value")
        return None if v is None else str(v)

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        d = self.defn
        if self.setting_mode == MODE_OVERRIDE:
            return {"source": d.get("source"), "cluster_value": d.get("cluster_value")}
        return None

    def _label(self) -> str:
        return self.coordinator.config_entry.title if self.setting_mode == MODE_CLUSTER else super()._label()

    async def set_setting(self, value: str) -> None:
        if self.setting_mode == MODE_OVERRIDE:
            payload, unit = {f"override.{self.key}": value}, self.unit_id
        elif self.setting_mode == MODE_UNIT:
            payload, unit = {self.key: value}, self.unit_id
        else:
            payload, unit = {self.key: value}, None
        body = await self._call(self.coordinator.call("POST", "/api/settings", payload, unit=unit))
        if isinstance(body, dict) and body.get("error"):
            raise HomeAssistantError(f"{self._label()}: {body['error']}")
        self.coordinator.apply_settings(unit, body)

    async def clear_override(self) -> None:
        """Back to the cluster value (inherit settings, per projector)."""
        if self.setting_mode != MODE_OVERRIDE:
            return
        body = await self._call(
            self.coordinator.call("POST", "/api/settings", {f"override.{self.key}": ""}, unit=self.unit_id)
        )
        self.coordinator.apply_settings(self.unit_id, body)
