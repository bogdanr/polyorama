"""Sensors: temperature, load, memory, storage, Wi-Fi, lifetime counters."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

from homeassistant.components.sensor import (
    SensorDeviceClass,
    SensorEntity,
    SensorEntityDescription,
    SensorStateClass,
)
from homeassistant.const import (
    PERCENTAGE,
    SIGNAL_STRENGTH_DECIBELS_MILLIWATT,
    EntityCategory,
    UnitOfInformation,
    UnitOfTemperature,
    UnitOfTime,
)
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry
from .entity import AdultEntity, PolyoramaEntity, add_dynamic, per_member


def _get(d: dict[str, Any], *path: str) -> Any:
    for p in path:
        if not isinstance(d, dict):
            return None
        d = d.get(p)
    return d


def _positive(v: Any) -> Any:
    """The agent reports -1 / null for values it couldn't read."""
    return v if isinstance(v, (int, float)) and v >= 0 else None


def _mem_used_pct(t: dict[str, Any]) -> float | None:
    total = _get(t, "memory", "total_mb")
    avail = _get(t, "memory", "available_mb")
    if not total or avail is None:
        return None
    return round(100.0 * (1 - avail / total), 1)


def _boot_time(t: dict[str, Any]) -> datetime | None:
    t_ms, up = t.get("t_ms"), t.get("uptime_s")
    if not t_ms or up is None:
        return None
    # Whole minutes, so the state doesn't change on every sample.
    boot_s = (t_ms / 1000 - up) // 60 * 60
    return datetime.fromtimestamp(boot_s, tz=timezone.utc)


def _lamp_hours(t: dict[str, Any]) -> float | None:
    s = _get(t, "counters", "lamp_s")
    return None if s is None else round(s / 3600, 2)


def _temperature(t: dict[str, Any]) -> float | None:
    """The projector's temperature: the agent's `temp.c` (the hotter of CPU and GPU, which track
    closely); older agents only send both, so take the higher one."""
    c = _positive(_get(t, "temp", "c"))
    if c is not None:
        return c
    both = [v for v in (_positive(_get(t, "temp", k)) for k in ("cpu_c", "gpu_c")) if v is not None]
    return max(both) if both else None


def _max_temperature(t: dict[str, Any]) -> float | None:
    c = _positive(_get(t, "counters", "max_c"))
    if c is not None:
        return c
    both = [v for v in (_positive(_get(t, "counters", k)) for k in ("max_cpu_c", "max_gpu_c")) if v is not None]
    return max(both) if both else None


ROOM_LIGHT_LEVELS = ["dark", "dim", "bright"]


@dataclass(frozen=True, kw_only=True)
class PolyoramaSensorDescription(SensorEntityDescription):
    value: Callable[[dict[str, Any]], Any]


SENSORS: tuple[PolyoramaSensorDescription, ...] = (
    PolyoramaSensorDescription(
        key="temperature",
        translation_key="temperature",
        device_class=SensorDeviceClass.TEMPERATURE,
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=UnitOfTemperature.CELSIUS,
        suggested_display_precision=1,
        value=_temperature,
    ),
    PolyoramaSensorDescription(
        key="cpu_usage",
        translation_key="cpu_usage",
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=PERCENTAGE,
        suggested_display_precision=0,
        value=lambda t: _positive(_get(t, "cpu", "usage_pct")),
    ),
    PolyoramaSensorDescription(
        key="memory_usage",
        translation_key="memory_usage",
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=PERCENTAGE,
        suggested_display_precision=0,
        value=_mem_used_pct,
    ),
    PolyoramaSensorDescription(
        key="memory_available",
        translation_key="memory_available",
        device_class=SensorDeviceClass.DATA_SIZE,
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=UnitOfInformation.MEGABYTES,
        entity_category=EntityCategory.DIAGNOSTIC,
        value=lambda t: _positive(_get(t, "memory", "available_mb")),
    ),
    PolyoramaSensorDescription(
        key="storage_free",
        translation_key="storage_free",
        device_class=SensorDeviceClass.DATA_SIZE,
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=UnitOfInformation.MEGABYTES,
        value=lambda t: _positive(_get(t, "storage", "free_mb")),
    ),
    PolyoramaSensorDescription(
        key="wifi_signal",
        translation_key="wifi_signal",
        device_class=SensorDeviceClass.SIGNAL_STRENGTH,
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=SIGNAL_STRENGTH_DECIBELS_MILLIWATT,
        entity_category=EntityCategory.DIAGNOSTIC,
        value=lambda t: (lambda v: v if isinstance(v, int) and -127 < v < 0 else None)(
            _get(t, "wifi", "rssi_dbm")
        ),
    ),
    PolyoramaSensorDescription(
        key="fan",
        translation_key="fan",
        state_class=SensorStateClass.MEASUREMENT,
        entity_category=EntityCategory.DIAGNOSTIC,
        entity_registry_enabled_default=False,
        value=lambda t: _positive(_get(t, "fan", "tach")),
    ),
    PolyoramaSensorDescription(
        key="boot_time",
        translation_key="boot_time",
        device_class=SensorDeviceClass.TIMESTAMP,
        entity_category=EntityCategory.DIAGNOSTIC,
        value=_boot_time,
    ),
    PolyoramaSensorDescription(
        key="temperature_alarm",
        translation_key="temperature_alarm",
        device_class=SensorDeviceClass.ENUM,
        options=["ok", "warn", "critical"],
        value=lambda t: _get(t, "alarm", "level"),
    ),
    PolyoramaSensorDescription(
        key="lamp_hours",
        translation_key="lamp_hours",
        device_class=SensorDeviceClass.DURATION,
        # TOTAL, not TOTAL_INCREASING: the agent saves the counter periodically, so a power cut
        # loses its last minutes; HA would read that small drop as a meter reset and count the
        # whole lifetime again in the long-term statistics.
        state_class=SensorStateClass.TOTAL,
        native_unit_of_measurement=UnitOfTime.HOURS,
        suggested_display_precision=1,
        value=_lamp_hours,
    ),
    PolyoramaSensorDescription(
        key="lamp_starts",
        translation_key="lamp_starts",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value=lambda t: _positive(_get(t, "counters", "lamp_starts")),
    ),
    PolyoramaSensorDescription(
        key="wakes",
        translation_key="wakes",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value=lambda t: _positive(_get(t, "counters", "wakes")),
    ),
    PolyoramaSensorDescription(
        key="boot_count",
        translation_key="boot_count",
        state_class=SensorStateClass.TOTAL_INCREASING,
        entity_category=EntityCategory.DIAGNOSTIC,
        value=lambda t: _positive(_get(t, "counters", "boot_count")),
    ),
    PolyoramaSensorDescription(
        key="max_temperature",
        translation_key="max_temperature",
        device_class=SensorDeviceClass.TEMPERATURE,
        native_unit_of_measurement=UnitOfTemperature.CELSIUS,
        suggested_display_precision=1,
        entity_category=EntityCategory.DIAGNOSTIC,
        value=_max_temperature,
    ),
    PolyoramaSensorDescription(
        key="kinect_people",
        translation_key="kinect_people",
        # Bodies the Kinect tracks right now (plan kinect-nvr-camera 3.2). Counts people, not
        # pixels, so it is unaffected by what the projector is showing or by the room being dark.
        state_class=SensorStateClass.MEASUREMENT,
        value=lambda t: _positive(_get(t, "kinect", "people", "count")),
    ),
    PolyoramaSensorDescription(
        key="room_light",
        translation_key="room_light",
        # The room's light, measured with the lamp off by a Kinect's colour camera or the HY450's
        # own camera (plan lamp-light-gate v1). Levels, not lux: the attributes carry the raw value.
        device_class=SensorDeviceClass.ENUM,
        options=ROOM_LIGHT_LEVELS,
        icon="mdi:brightness-6",
        value=lambda t: _get(t, "room_light", "level") if _get(t, "room_light", "level") in ROOM_LIGHT_LEVELS else None,
    ),
)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    add_dynamic(entry, async_add_entities, per_member(
        lambda c, uid: (PolyoramaSensor(c, uid, d) for d in SENSORS)
    ))
    if entry.runtime_data.cluster_id:
        async_add_entities(AdultSensor(entry.runtime_data, d) for d in ADULT_SENSORS)


# The adult section's reading (adult plan v2), from `/api/adult` `state`: None while no adult
# scene runs. A blueprint can make the room's lights follow the level and the phase.
ADULT_PHASES = ["rest", "build", "peak", "afterglow"]

ADULT_SENSORS: tuple[PolyoramaSensorDescription, ...] = (
    PolyoramaSensorDescription(
        key="adult_level",
        translation_key="adult_level",
        icon="mdi:fire",
        state_class=SensorStateClass.MEASUREMENT,
        native_unit_of_measurement=PERCENTAGE,
        value=lambda s: s.get("level_pct"),
    ),
    PolyoramaSensorDescription(
        key="adult_phase",
        translation_key="adult_phase",
        icon="mdi:heart-pulse",
        device_class=SensorDeviceClass.ENUM,
        options=ADULT_PHASES,
        value=lambda s: s.get("phase") if s.get("phase") in ADULT_PHASES else None,
    ),
    PolyoramaSensorDescription(
        key="adult_people",
        translation_key="adult_people",
        icon="mdi:account-multiple",
        state_class=SensorStateClass.MEASUREMENT,
        value=lambda s: s.get("people"),
    ),
)


class AdultSensor(AdultEntity, SensorEntity):
    entity_description: PolyoramaSensorDescription

    def __init__(self, coordinator, description: PolyoramaSensorDescription) -> None:
        super().__init__(coordinator, description.key)
        self.entity_description = description

    @property
    def native_value(self) -> Any:
        return self.entity_description.value(self.adult_state) if self.adult_state else None

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        if self.entity_description.key != "adult_level" or not self.adult_state:
            return None
        s = self.adult_state
        return {k: s.get(k) for k in ("tension", "touch", "energy", "bpm", "simulated", "kid_blackout")}


class PolyoramaSensor(PolyoramaEntity, SensorEntity):
    entity_description: PolyoramaSensorDescription

    def __init__(self, coordinator, unit_id: str, description: PolyoramaSensorDescription) -> None:
        super().__init__(coordinator, unit_id, description.key)
        self.entity_description = description

    @property
    def native_value(self) -> Any:
        return self.entity_description.value(self.telemetry)

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        if self.entity_description.key != "room_light":
            return None
        r = self.telemetry.get("room_light")
        if not isinstance(r, dict):
            return None
        # value: the source's own unit (not lux); age_s: the reading's age (measured with the lamp
        # off, or on over a dark picture: lit); blocks: presence would not light the lamp now
        # (setting presence_max_light).
        return {k: r.get(k) for k in ("value", "source", "unit", "age_s", "lit", "gate", "blocks")}
