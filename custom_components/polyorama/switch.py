"""Power switch per projector (wake / standby through the agent's safety rules), plus the boolean
settings of the registry (e.g. auto keystone)."""

from __future__ import annotations

from typing import Any

from homeassistant.components.switch import SwitchEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry
from .entity import AdultEntity, PolyoramaEntity, add_dynamic, per_member
from .setting import setting_entities, SettingMixin


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    if entry.runtime_data.cluster_id:
        async_add_entities([AdultSwitch(entry.runtime_data, "adult")])
    add_dynamic(entry, async_add_entities, per_member(lambda c, uid: [PowerSwitch(c, uid, "power")]))
    add_dynamic(entry, async_add_entities, setting_entities({"bool"}, SettingSwitch))


class PowerSwitch(PolyoramaEntity, SwitchEntity):
    """On = the projector is awake.

    The agent refuses standby only when it can't guard it (no device admin, failed watchdog
    write; the attribute `guard` names the problem, `ok` otherwise), and rate-limits
    automations (minimum on-time, minimum gap between wakes): those refusals show up as errors.
    """

    _attr_translation_key = "power"

    @property
    def is_on(self) -> bool | None:
        return (self.telemetry.get("power") or {}).get("interactive")

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        g = self.status.get("guard") or {}
        return {"guard": g.get("state") or g.get("mode")}

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self.unit_call("POST", "/api/power", {"state": "wake"})
        await self.coordinator.async_request_refresh()

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self.unit_call("POST", "/api/power", {"state": "standby"})
        await self.coordinator.async_request_refresh()


class AdultSwitch(AdultEntity, SwitchEntity):
    """On = the adult section is unlocked (until the next reboot, on every projector). Turning it
    on is refused unless `adult_ha_unlock` was enabled from the web UI; off locks at once and
    stops a running adult scene."""

    _attr_translation_key = "adult"
    _attr_icon = "mdi:heart-lock"
    _always_available = True

    @property
    def is_on(self) -> bool | None:
        return self.adult.get("unlocked")

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {"ha_unlock": self.adult.get("ha_unlock"), "running": self.adult.get("running")}

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._call(self.coordinator.adult_call({"action": "unlock"}))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._call(self.coordinator.adult_call({"action": "lock"}))


class SettingSwitch(SettingMixin, SwitchEntity):
    @property
    def is_on(self) -> bool | None:
        v = self.setting_value
        return None if v is None else v == "true"

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self.set_setting("true")

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self.set_setting("false")


