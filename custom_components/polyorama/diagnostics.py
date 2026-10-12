"""Diagnostics: the cluster state as HA sees it, with the token and secrets redacted."""

from __future__ import annotations

from typing import Any

from homeassistant.components.diagnostics import async_redact_data
from homeassistant.core import HomeAssistant

from .const import CONF_TOKEN
from .coordinator import PolyoramaConfigEntry

TO_REDACT = {CONF_TOKEN, "token", "secret", "pin", "session", "serial", "mac", "bssid", "ssid"}


async def async_get_config_entry_diagnostics(
    hass: HomeAssistant, entry: PolyoramaConfigEntry
) -> dict[str, Any]:
    c = entry.runtime_data
    out: dict[str, Any] = {"entry": async_redact_data(dict(entry.data), TO_REDACT)}
    if c is not None:
        out["coordinator"] = {
            "cluster_id": c.cluster_id,
            "clustered": c.clustered,
            "addresses": [a.address for a in c.apis],
            "active": c.api.address,
            "stream_connected": c.stream_connected,
            "last_update_success": c.last_update_success,
        }
        out["data"] = async_redact_data(c.data or {}, TO_REDACT)
    return out
