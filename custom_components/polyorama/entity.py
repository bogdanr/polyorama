"""Base entities: one HA device per projector (member) plus one cluster device (cluster plan C7.3).

Identifiers and unique ids are the same as with one config entry per projector (`<unit_id>_<key>`,
`cluster_<cluster_id>_<key>`), so entity ids and history survive the move to one entry per cluster.
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from typing import Any

from homeassistant.core import callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity import Entity
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.update_coordinator import CoordinatorEntity

from .api import PolyoramaAuthError, PolyoramaError, PolyoramaRefused
from .const import DOMAIN, MANUFACTURER
from .coordinator import PolyoramaConfigEntry, PolyoramaCoordinator


def cluster_device_id(cluster_id: str) -> tuple[str, str]:
    return (DOMAIN, f"cluster_{cluster_id}")


class PolyoramaBase(CoordinatorEntity[PolyoramaCoordinator]):
    _attr_has_entity_name = True

    @property
    def presets(self) -> list[dict[str, Any]]:
        return ((self.coordinator.data or {}).get("presets") or {}).get("presets") or []

    def _label(self) -> str:
        return self.coordinator.config_entry.title

    async def _call(self, coro: Any) -> Any:
        """Run a command; turn the agent's refusals into readable HA errors."""
        try:
            return await coro
        except PolyoramaRefused as err:
            raise HomeAssistantError(f"{self._label()}: {err}") from err
        except PolyoramaAuthError as err:
            self.coordinator.config_entry.async_start_reauth(self.hass)
            raise HomeAssistantError(f"{self._label()}: not paired any more ({err})") from err
        except PolyoramaError as err:
            raise HomeAssistantError(f"{self._label()}: {err}") from err


class PolyoramaEntity(PolyoramaBase):
    """An entity of one projector; available while that member is online."""

    def __init__(self, coordinator: PolyoramaCoordinator, unit_id: str, key: str) -> None:
        super().__init__(coordinator)
        self.unit_id = unit_id
        m = coordinator.member(unit_id)
        status = m.get("status") or {}
        self._attr_unique_id = f"{unit_id}_{key}"
        self._attr_device_info = DeviceInfo(
            identifiers={(DOMAIN, unit_id)},
            name=str(m.get("name") or f"Polyorama {int(m.get('wall') or 0) + 1}"),
            manufacturer=MANUFACTURER,
            model=str(status.get("model") or "projector"),
            sw_version=status.get("version") or m.get("version"),
            # One web UI configures every member (C6): open it on the node HA talks to.
            configuration_url=coordinator.api.base_url,
            via_device=cluster_device_id(coordinator.cluster_id) if coordinator.cluster_id else None,
        )

    @property
    def available(self) -> bool:
        return super().available and self.coordinator.online(self.unit_id)

    @property
    def member(self) -> dict[str, Any]:
        return self.coordinator.member(self.unit_id)

    @property
    def telemetry(self) -> dict[str, Any]:
        return self.member.get("telemetry") or {}

    @property
    def status(self) -> dict[str, Any]:
        return self.member.get("status") or {}

    def _label(self) -> str:
        return str(self.member.get("name") or self.unit_id)

    def unit_call(self, method: str, path: str, payload: dict[str, Any] | None = None) -> Any:
        """[path] on this projector (relayed by the active node)."""
        return self._call(self.coordinator.call(method, path, payload, unit=self.unit_id))


class ClusterEntity(PolyoramaBase):
    """An entity of the cluster device (group commands, presets, cluster-wide settings)."""

    def __init__(self, coordinator: PolyoramaCoordinator, key: str) -> None:
        super().__init__(coordinator)
        cid = coordinator.cluster_id
        self._attr_unique_id = f"cluster_{cid}_{key}"
        self._attr_device_info = DeviceInfo(identifiers={cluster_device_id(str(cid))})

    def cluster_call(self, method: str, path: str, payload: dict[str, Any] | None = None) -> Any:
        return self._call(self.coordinator.call(method, path, payload))


class AdultEntity(ClusterEntity):
    """The adult section (adult plan v2), on the cluster device: one lock and one running scene
    for every wall. Unlocking from HA works only with the agent's `adult_ha_unlock` setting on;
    everything else is available only while the section is unlocked."""

    @property
    def adult(self) -> dict[str, Any]:
        return (self.coordinator.data or {}).get("adult") or {}

    @property
    def adult_state(self) -> dict[str, Any]:
        return self.adult.get("state") or {}

    @property
    def available(self) -> bool:
        return super().available and "unlocked" in self.adult and (
            self._always_available or bool(self.adult.get("unlocked"))
        )

    _always_available = False


def add_dynamic(
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
    make: Callable[[PolyoramaCoordinator], Iterable[Entity]],
) -> None:
    """Add what [make] returns now and after each update (new members, presets, settings), once
    per unique id. Entities of members that left are removed with their device (__init__)."""
    coordinator = entry.runtime_data
    known: set[str] = set()
    last: list[Any] = [None]

    @callback
    def check() -> None:
        # Telemetry updates keep these objects as they are: only look again when they change.
        data = coordinator.data or {}
        sig = (frozenset(coordinator.members()), id(data.get("settings")), id(data.get("presets")))
        if sig == last[0]:
            return
        last[0] = sig
        new = [e for e in make(coordinator) if e.unique_id and e.unique_id not in known]
        known.update(e.unique_id for e in new if e.unique_id)
        if new:
            async_add_entities(new)

    check()
    entry.async_on_unload(coordinator.async_add_listener(check))


def per_member(
    factory: Callable[[PolyoramaCoordinator, str], Iterable[Entity]],
) -> Callable[[PolyoramaCoordinator], Iterable[Entity]]:
    def make(c: PolyoramaCoordinator) -> Iterable[Entity]:
        for uid in list(c.members()):
            yield from factory(c, uid)

    return make
