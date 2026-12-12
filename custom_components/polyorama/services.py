"""Ferestre / Windows in Home Assistant (plan camera-windows v1): a camera over whatever the walls show.

`polyorama.show_camera` puts a camera over everything on the projectors picked (apps such as YouTube or Plex
included) for a few seconds, then the walls go back to what they showed; `polyorama.hide_camera` takes it away
sooner. The camera is a Home Assistant camera entity (its stream address is asked of Home Assistant), a camera
added on the Windows page (`source`), or an RTSP / HLS address. Home Assistant does the rest: the chime, lighting
a wall, when to call it (a ring, a person in the yard while the alarm is armed).
"""

from __future__ import annotations

import logging
from typing import Any

import voluptuous as vol

from homeassistant.components.camera import async_get_stream_source
from homeassistant.config_entries import ConfigEntryState
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.exceptions import HomeAssistantError, ServiceValidationError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers import device_registry as dr

from .api import PolyoramaError
from .const import DOMAIN

_LOGGER = logging.getLogger(__name__)

SHOW = "show_camera"
HIDE = "hide_camera"

_TARGET = {
    vol.Optional("device_id"): vol.All(cv.ensure_list, [cv.string]),
    vol.Optional("entity_id"): cv.match_all,
    vol.Optional("area_id"): cv.match_all,
    vol.Optional("floor_id"): cv.match_all,
    vol.Optional("label_id"): cv.match_all,
}

SHOW_SCHEMA = vol.Schema(
    {
        vol.Optional("camera"): cv.entity_id,
        vol.Optional("source"): cv.string,
        vol.Optional("url"): cv.string,
        vol.Optional("name"): cv.string,
        vol.Optional("duration", default=10): vol.All(vol.Coerce(int), vol.Range(min=1, max=600)),
        vol.Optional("size", default=0.8): vol.All(vol.Coerce(float), vol.Range(min=0.3, max=1.0)),
        **_TARGET,
    }
)
HIDE_SCHEMA = vol.Schema(_TARGET)


def _targets(hass: HomeAssistant, call: ServiceCall) -> list[tuple[Any, str]]:
    """(coordinator, units) per Polyorama home: the projectors picked, `all` for a home's own device or when
    nothing is picked."""
    loaded = {
        e.entry_id: e.runtime_data
        for e in hass.config_entries.async_entries(DOMAIN)
        if e.state is ConfigEntryState.LOADED and e.runtime_data is not None
    }
    if not loaded:
        raise HomeAssistantError("No Polyorama home is loaded")
    devices = call.data.get("device_id") or []
    if not devices:
        return [(c, "all") for c in loaded.values()]
    reg = dr.async_get(hass)
    picked: dict[str, set[str] | None] = {}
    for device_id in devices:
        dev = reg.async_get(device_id)
        entry_id = next((e for e in (dev.config_entries if dev else ()) if e in loaded), None)
        if dev is None or entry_id is None:
            raise ServiceValidationError(f"{device_id} is not a Polyorama projector")
        for dom, ident in dev.identifiers:
            if dom != DOMAIN:
                continue
            if ident.startswith("cluster_"):
                picked[entry_id] = None  # the home itself: every wall
            elif picked.get(entry_id, set()) is not None:
                picked.setdefault(entry_id, set()).add(ident)
    return [(loaded[e], "all" if units is None else ",".join(sorted(units))) for e, units in picked.items()]


async def _send(hass: HomeAssistant, call: ServiceCall, path: str, payload: dict[str, Any]) -> None:
    failed: list[str] = []
    for coordinator, units in _targets(hass, call):
        try:
            body = await coordinator.call("POST", path, {**payload, "units": units})
        except PolyoramaError as err:
            raise HomeAssistantError(f"Polyorama: {err}") from err
        if not body.get("ok"):
            failed.append(body.get("error") or str(body.get("failed") or "no projector answered"))
        elif body.get("failed"):
            _LOGGER.warning("%s: some projectors did not show it: %s", path, body["failed"])
    if failed:
        raise HomeAssistantError("Polyorama: " + "; ".join(failed))


def async_setup_services(hass: HomeAssistant) -> None:
    """Registered once for every Polyorama home (they share the actions)."""
    if hass.services.has_service(DOMAIN, SHOW):
        return

    async def show(call: ServiceCall) -> None:
        payload: dict[str, Any] = {"s": call.data["duration"], "size": call.data["size"]}
        camera = call.data.get("camera")
        if camera:
            url = await async_get_stream_source(hass, camera)
            if not url:
                raise ServiceValidationError(f"{camera} has no stream the projectors can play")
            state = hass.states.get(camera)
            payload["url"] = url
            payload["name"] = call.data.get("name") or (state.name if state else camera)
        elif call.data.get("source"):
            payload["source"] = call.data["source"]
        elif call.data.get("url"):
            payload["url"] = call.data["url"]
            payload["name"] = call.data.get("name") or "Camera"
        else:
            raise ServiceValidationError("Pick a camera, a Polyorama camera (source) or a stream (url)")
        await _send(hass, call, "/api/windows/show", payload)

    async def hide(call: ServiceCall) -> None:
        await _send(hass, call, "/api/windows/hide", {})

    hass.services.async_register(DOMAIN, SHOW, show, schema=SHOW_SCHEMA)
    hass.services.async_register(DOMAIN, HIDE, hide, schema=HIDE_SCHEMA)
