"""Number settings from the registry (alarm thresholds, picture values, idle minutes, wall).

A v1 agent (no registry) keeps the two alarm thresholds of before, through `POST /api/alarm`.
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.number import NumberDeviceClass, NumberEntity, NumberMode
from homeassistant.const import PERCENTAGE, EntityCategory, UnitOfTemperature
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry, PolyoramaCoordinator
from .entity import PolyoramaEntity, add_dynamic, per_member
from .setting import SettingMixin, setting_entities


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    c = entry.runtime_data
    if c.clustered:
        add_dynamic(entry, async_add_entities, setting_entities({"int"}, SettingNumber))
    else:
        add_dynamic(entry, async_add_entities, per_member(
            lambda c, uid: [AlarmThreshold(c, uid, "warn_c"), AlarmThreshold(c, uid, "crit_c")]
        ))


class SettingNumber(SettingMixin, NumberEntity):
    _attr_native_step = 1

    def _init_setting(self, d: dict[str, Any]) -> None:
        if self.key.startswith("alarm_"):
            self._attr_device_class = NumberDeviceClass.TEMPERATURE
            self._attr_native_unit_of_measurement = UnitOfTemperature.CELSIUS
        elif self.key == "volume":
            self._attr_native_unit_of_measurement = PERCENTAGE
            self._attr_icon = "mdi:volume-high"
            self._attr_entity_category = None  # a control on the device card, not a config value

    @property
    def native_min_value(self) -> float:
        return float(self.defn.get("min") or 0)

    @property
    def native_max_value(self) -> float:
        return float(self.defn.get("max") if self.defn.get("max") is not None else 100)

    @property
    def mode(self) -> NumberMode:
        if self.key == "wall" or self.key.startswith("alarm_"):
            return NumberMode.BOX
        return NumberMode.SLIDER if self.native_max_value - self.native_min_value >= 20 else NumberMode.BOX

    @property
    def native_value(self) -> float | None:
        v = self.setting_value
        try:
            return None if v in (None, "") else float(v)
        except ValueError:
            return None

    async def async_set_native_value(self, value: float) -> None:
        await self.set_setting(str(int(value)))


class AlarmThreshold(PolyoramaEntity, NumberEntity):
    """v1 agents only."""

    _attr_device_class = NumberDeviceClass.TEMPERATURE
    _attr_native_unit_of_measurement = UnitOfTemperature.CELSIUS
    _attr_native_min_value = 50
    _attr_native_max_value = 110
    _attr_native_step = 1
    _attr_mode = NumberMode.BOX
    _attr_entity_category = EntityCategory.CONFIG

    def __init__(self, coordinator: PolyoramaCoordinator, unit_id: str, field: str) -> None:
        super().__init__(coordinator, unit_id, f"alarm_{field}")
        self._field = field
        self._attr_translation_key = "set_alarm_warn_c" if field == "warn_c" else "set_alarm_crit_c"

    @property
    def native_value(self) -> float | None:
        return (self.telemetry.get("alarm") or {}).get(self._field)

    async def async_set_native_value(self, value: float) -> None:
        alarm = self.telemetry.get("alarm") or {}
        warn = int(value) if self._field == "warn_c" else int(alarm.get("warn_c", 80))
        crit = int(value) if self._field == "crit_c" else int(alarm.get("crit_c", 85))
        await self.unit_call("POST", "/api/alarm", {"warn": warn, "crit": crit})
        await self.coordinator.async_request_refresh()
