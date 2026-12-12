"""Polyorama: projection art and multi-wall shows for Magcubic projectors.

One config entry per cluster (cluster plan C7): HA reads every projector through any member and
fails over along the member list. Entries made before clusters (one per projector, VERSION 1) are
migrated on setup: the first one of a cluster becomes the cluster's entry, the others hand their
devices and entities to it (same unique ids: entity ids and history stay) and remove themselves.
"""

from __future__ import annotations

import asyncio
import logging

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import ConfigEntryNotReady
from homeassistant.helpers import (
    config_validation as cv,
    device_registry as dr,
    entity_registry as er,
    issue_registry as ir,
)
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from .api import PolyoramaApi, PolyoramaError
from .const import (
    CONF_CLUSTER_ID,
    CONF_HOSTS,
    CONF_TOKEN,
    DEFAULT_PORT,
    DOMAIN,
    MANUFACTURER,
    SENSORS_RETIRED,
    SETTINGS_RETIRED,
)
from .coordinator import (
    PolyoramaConfigEntry,
    PolyoramaCoordinator,
    entry_addresses,
    is_cluster_api,
    split_address,
)
from .entity import cluster_device_id
from .services import async_setup_services

_LOGGER = logging.getLogger(__name__)

PLATFORMS: list[Platform] = [
    Platform.BINARY_SENSOR,
    Platform.BUTTON,
    Platform.CAMERA,
    Platform.EVENT,
    Platform.LIGHT,
    Platform.NUMBER,
    Platform.SELECT,
    Platform.SENSOR,
    Platform.SWITCH,
    Platform.TEXT,
]


CONFIG_SCHEMA = cv.config_entry_only_config_schema(DOMAIN)


async def async_setup(hass: HomeAssistant, config: dict) -> bool:
    """The actions every Polyorama home shares: a camera over whatever the walls show (Ferestre)."""
    async_setup_services(hass)
    return True


async def async_migrate_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """VERSION 1 (one projector, host/port) -> 2 (address list). Which cluster it belongs to is
    found at setup, when the network is there."""
    if entry.version == 1:
        hosts = entry_addresses(dict(entry.data))
        hass.config_entries.async_update_entry(
            entry, data={**entry.data, CONF_HOSTS: hosts}, version=2
        )
        _LOGGER.info("%s: migrated to one entry per cluster (pending)", entry.title)
    return True


def _lock(hass: HomeAssistant) -> asyncio.Lock:
    return hass.data.setdefault(DOMAIN, {}).setdefault("adopt_lock", asyncio.Lock())


async def _adopt_cluster(hass: HomeAssistant, entry: PolyoramaConfigEntry) -> bool:
    """An entry without a cluster id: ask its projector. Returns False when the entry was merged
    into its cluster's entry (and is being removed)."""
    session = async_get_clientsession(hass)
    info = None
    for addr in entry_addresses(dict(entry.data)):
        try:
            info = await PolyoramaApi(session, *split_address(addr), entry.data.get(CONF_TOKEN)).info()
            break
        except PolyoramaError:
            continue
    if info is None:
        raise ConfigEntryNotReady(f"{entry.title}: no address answers")
    if not is_cluster_api(info):
        return True  # v1 agent: stays an entry of its own
    cid = str(info["cluster_id"])
    async with _lock(hass):
        target = next(
            (
                e
                for e in hass.config_entries.async_entries(DOMAIN)
                if e.entry_id != entry.entry_id
                and (e.unique_id == cid or e.data.get(CONF_CLUSTER_ID) == cid)
            ),
            None,
        )
        if target is not None:
            _merge_into(hass, entry, target)
            return False
        addrs = entry_addresses(dict(entry.data))
        for m in info.get("members") or []:
            a = str(m.get("addr") or "")
            if a:
                addrs.append(a if ":" in a else f"{a}:{DEFAULT_PORT}")
        hass.config_entries.async_update_entry(
            entry,
            unique_id=cid,
            title="Polyorama",
            data={**entry.data, CONF_CLUSTER_ID: cid, CONF_HOSTS: list(dict.fromkeys(addrs))},
        )
        _LOGGER.info("%s is now the entry of cluster %s", entry.entry_id, cid)
    return True


@callback
def _drop_retired_settings(hass: HomeAssistant, entry: ConfigEntry) -> None:
    """Remove the entities of retired settings (`..._set_ambient`, `..._set_remote`) and sensors
    (CPU/GPU temperatures, now one `temperature`): the agent no longer has them, so they would
    stay 'unavailable' forever."""
    ent_reg = er.async_get(hass)
    suffixes = tuple(f"_set_{k}" for k in SETTINGS_RETIRED) + tuple(f"_{k}" for k in SENSORS_RETIRED)
    for e in er.async_entries_for_config_entry(ent_reg, entry.entry_id):
        if e.unique_id.endswith(suffixes):
            _LOGGER.info("%s: removing retired entity %s", entry.title, e.entity_id)
            ent_reg.async_remove(e.entity_id)


@callback
def _merge_into(hass: HomeAssistant, entry: ConfigEntry, target: ConfigEntry) -> None:
    """Hand this entry's devices and entities to the cluster's entry, then remove this entry."""
    dev_reg = dr.async_get(hass)
    ent_reg = er.async_get(hass)
    for e in er.async_entries_for_config_entry(ent_reg, entry.entry_id):
        ent_reg.async_update_entity(e.entity_id, config_entry_id=target.entry_id)
    for d in dr.async_entries_for_config_entry(dev_reg, entry.entry_id):
        dev_reg.async_update_device(d.id, add_config_entry_id=target.entry_id)
        dev_reg.async_update_device(d.id, remove_config_entry_id=entry.entry_id)
    _LOGGER.info("%s: merged into the cluster entry %s", entry.title, target.title)
    # Tell the owner why an entry disappeared (entity ids and history are kept).
    ir.async_create_issue(
        hass,
        DOMAIN,
        f"merged_{entry.entry_id}",
        is_fixable=False,
        is_persistent=False,
        severity=ir.IssueSeverity.WARNING,
        translation_key="entries_merged",
        translation_placeholders={"old": entry.title, "new": target.title},
    )
    # The target creates this member's entities itself (from the cluster state), reusing these
    # registry entries: no reload needed.
    hass.async_create_task(hass.config_entries.async_remove(entry.entry_id))


async def async_setup_entry(hass: HomeAssistant, entry: PolyoramaConfigEntry) -> bool:
    if not entry.data.get(CONF_CLUSTER_ID) and not await _adopt_cluster(hass, entry):
        entry.runtime_data = None  # type: ignore[assignment]
        return True

    coordinator = PolyoramaCoordinator(hass, entry)
    await coordinator.async_config_entry_first_refresh()
    entry.runtime_data = coordinator
    _drop_retired_settings(hass, entry)

    if coordinator.cluster_id:
        dr.async_get(hass).async_get_or_create(
            config_entry_id=entry.entry_id,
            identifiers={cluster_device_id(coordinator.cluster_id)},
            name=entry.title,
            manufacturer=MANUFACTURER,
            model="cluster",
            configuration_url=coordinator.api.base_url,
        )
        entry.async_on_unload(coordinator.async_add_listener(lambda: _drop_left_members(hass, entry)))

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    entry.async_create_background_task(
        hass, coordinator.async_run_stream(), f"polyorama events {entry.title}"
    )
    return True


@callback
def _drop_left_members(hass: HomeAssistant, entry: PolyoramaConfigEntry) -> None:
    """A projector removed from the cluster: its device (and entities) leave HA too."""
    c = entry.runtime_data
    if c is None or not c.last_update_success or not c.members():
        return
    keep = set(c.members()) | {cluster_device_id(str(c.cluster_id))[1]}
    dev_reg = dr.async_get(hass)
    for d in dr.async_entries_for_config_entry(dev_reg, entry.entry_id):
        ids = {i for (dom, i) in d.identifiers if dom == DOMAIN}
        if ids and not ids & keep:
            _LOGGER.info("%s: %s left the cluster, removing its device", entry.title, d.name)
            dev_reg.async_update_device(d.id, remove_config_entry_id=entry.entry_id)


async def async_remove_config_entry_device(
    hass: HomeAssistant, entry: PolyoramaConfigEntry, device: dr.DeviceEntry
) -> bool:
    """Only devices of projectors that are no longer members can be deleted by hand."""
    c = entry.runtime_data
    if c is None:
        return True
    ids = {i for (dom, i) in device.identifiers if dom == DOMAIN}
    return not ids & (set(c.members()) | {f"cluster_{c.cluster_id}"})


async def async_unload_entry(hass: HomeAssistant, entry: PolyoramaConfigEntry) -> bool:
    # The background task is cancelled by HA when the entry unloads.
    if entry.runtime_data is None:
        return True
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
