"""Config flow: one entry per cluster (cluster plan C7.1).

Address of any projector -> pairing code shown on its wall (or the cluster PIN) -> token. The PIN and
the tokens are shared by the whole cluster, so one pairing works on every member; the entry then
follows the member list by itself (failover, DHCP moves, joins). A v1 agent (no cluster) still gets
an entry of its own, keyed by its unit id.
"""

from __future__ import annotations

from collections.abc import Mapping
import logging
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.const import CONF_HOST, CONF_PORT
from homeassistant.core import callback
from homeassistant.helpers import selector
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.service_info.zeroconf import ZeroconfServiceInfo

from .api import (
    PolyoramaApi,
    PolyoramaAuthError,
    PolyoramaConnectionError,
    PolyoramaError,
    PolyoramaRefused,
)
from .const import (
    API_VERSION_MAX,
    API_VERSION_MIN,
    CLIENT_NAME,
    CONF_CLUSTER_ID,
    CONF_HOSTS,
    CONF_LIGHT_BRIGHTNESS,
    CONF_LIGHT_CONTENT,
    CONF_LIGHT_FADE,
    CONF_LIGHT_MASK,
    CONF_LIGHT_OFF_BEHAVIOR,
    CONF_LIGHT_ON_BEHAVIOR,
    CONF_LIGHT_RGB,
    CONF_LIGHT_TEMP,
    CONF_LIGHT_TRANSITION,
    CONF_TOKEN,
    DEFAULT_LIGHT_BRIGHTNESS,
    DEFAULT_LIGHT_FADE_MS,
    DEFAULT_LIGHT_MASK,
    DEFAULT_LIGHT_RGB,
    DEFAULT_LIGHT_TRANSITION,
    DEFAULT_PORT,
    DOMAIN,
    LIGHT_OFF_BEHAVIORS,
    LIGHT_ON_BEHAVIORS,
    MAX_FADE_MS,
)
from .coordinator import entry_addresses, is_cluster_api

_LOGGER = logging.getLogger(__name__)


class PolyoramaConfigFlow(ConfigFlow, domain=DOMAIN):
    """Add a Polyorama cluster (or one v1 projector)."""

    VERSION = 2

    def __init__(self) -> None:
        self._host = ""
        self._port = DEFAULT_PORT
        self._info: dict[str, Any] = {}

    def _api(self, token: str | None = None) -> PolyoramaApi:
        return PolyoramaApi(async_get_clientsession(self.hass), self._host, self._port, token)

    def _addresses(self) -> list[str]:
        """This address first, then every member the node knows (failover order)."""
        out = [f"{self._host}:{self._port}"]
        for m in sorted(self._info.get("members") or [], key=lambda m: m.get("wall", 99)):
            a = str(m.get("addr") or "")
            if a:
                out.append(a if ":" in a else f"{a}:{DEFAULT_PORT}")
        return list(dict.fromkeys(out))

    async def _identify(self) -> ConfigFlowResult | None:
        """Read /api/info and claim the entry's unique id; an abort result if it's known/unusable."""
        api_version = int(self._info.get("api_version", 0))
        if not API_VERSION_MIN <= api_version <= API_VERSION_MAX:
            return self.async_abort(
                reason="unsupported_api", description_placeholders={"version": str(api_version)}
            )
        if is_cluster_api(self._info):
            cid = str(self._info["cluster_id"])
            # A projector of a cluster that HA already has, maybe from a v1 entry being merged.
            for entry in self._async_current_entries(include_ignore=False):
                if entry.data.get(CONF_CLUSTER_ID) == cid and entry.unique_id != cid:
                    return self.async_abort(reason="already_configured")
            await self.async_set_unique_id(cid)
            self._abort_if_unique_id_configured()
        else:
            await self.async_set_unique_id(str(self._info["unit_id"]))
            self._abort_if_unique_id_configured(
                updates={CONF_HOSTS: [f"{self._host}:{self._port}"]}
            )
        return None

    async def async_step_zeroconf(self, discovery_info: ZeroconfServiceInfo) -> ConfigFlowResult:
        """A projector advertising `_polyorama._tcp` (W6). Every member of a known cluster is
        ignored (the entry already follows its members); a new cluster is offered once."""
        props = discovery_info.properties
        unit_id = str(props.get("id") or "")
        if not unit_id:
            return self.async_abort(reason="cannot_connect")
        cid = str(props.get("cluster") or "")
        if cid:
            await self.async_set_unique_id(cid)
            self._abort_if_unique_id_configured()
            for entry in self._async_current_entries(include_ignore=False):
                if entry.data.get(CONF_CLUSTER_ID) == cid:
                    return self.async_abort(reason="already_configured")
        else:
            await self.async_set_unique_id(unit_id)
            self._abort_if_unique_id_configured()
        # Entries from before clusters (keyed by unit id) are merged by their own setup.
        for entry in self._async_current_entries(include_ignore=False):
            if entry.unique_id == unit_id:
                return self.async_abort(reason="already_configured")
        self._host = str(discovery_info.ip_address)
        self._port = discovery_info.port or DEFAULT_PORT
        try:
            self._info = await self._api().info()
        except PolyoramaError:
            return self.async_abort(reason="cannot_connect")
        if (result := await self._identify()) is not None:
            return result
        self.context["title_placeholders"] = {"name": self._title()}
        return await self.async_step_zeroconf_confirm()

    async def async_step_zeroconf_confirm(
        self, user_input: dict[str, Any] | None = None
    ) -> ConfigFlowResult:
        if user_input is not None:
            return await self.async_step_pair()
        return self.async_show_form(
            step_id="zeroconf_confirm",
            description_placeholders={"name": self._title(), "host": self._host},
        )

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            self._host = user_input[CONF_HOST].strip()
            self._port = int(user_input.get(CONF_PORT, DEFAULT_PORT))
            try:
                self._info = await self._api().info()
            except PolyoramaError:
                errors["base"] = "cannot_connect"
            else:
                if (result := await self._identify()) is not None:
                    return result
                return await self.async_step_pair()

        schema = vol.Schema(
            {
                vol.Required(CONF_HOST, default=self._host): str,
                vol.Optional(CONF_PORT, default=self._port): int,
            }
        )
        return self.async_show_form(step_id="user", data_schema=schema, errors=errors)

    async def async_step_pair(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        """Ask the wall for a code, then exchange it for a token (valid on every member)."""
        errors: dict[str, str] = {}
        if user_input is not None:
            try:
                token = await self._api().pair_finish(CLIENT_NAME, code=user_input["code"].strip())
            except PolyoramaAuthError:
                errors["base"] = "invalid_code"
            except PolyoramaError:
                errors["base"] = "cannot_connect"
            else:
                return await self._finish(token)
        else:
            try:
                await self._api().pair_start(CLIENT_NAME)
            except PolyoramaRefused:
                # The launcher isn't in front (e.g. lamp off): use the PIN if there is one.
                if self._info.get("auth", {}).get("pin_set"):
                    return await self.async_step_pin()
                # No PIN on the cluster: its API is open, nothing to pair yet.
                return await self._finish(None)
            except PolyoramaConnectionError:
                errors["base"] = "cannot_connect"

        return self.async_show_form(
            step_id="pair",
            data_schema=vol.Schema({vol.Required("code"): str}),
            errors=errors,
            description_placeholders={"name": self._unit_name()},
        )

    async def async_step_pin(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            try:
                token = await self._api().pair_finish(CLIENT_NAME, pin=user_input["pin"].strip())
            except PolyoramaRefused:
                errors["base"] = "too_many_attempts"
            except PolyoramaAuthError:
                errors["base"] = "invalid_pin"
            except PolyoramaError:
                errors["base"] = "cannot_connect"
            else:
                return await self._finish(token)
        return self.async_show_form(
            step_id="pin",
            data_schema=vol.Schema({vol.Required("pin"): str}),
            errors=errors,
            description_placeholders={"name": self._unit_name()},
        )

    async def async_step_reauth(self, entry_data: Mapping[str, Any]) -> ConfigFlowResult:
        """Pair again through the first member that answers."""
        for addr in entry_addresses(dict(entry_data)):
            host, _, port = addr.rpartition(":")
            self._host, self._port = host, int(port) if port.isdigit() else DEFAULT_PORT
            try:
                self._info = await self._api().info()
            except PolyoramaError:
                continue
            return await self.async_step_pair()
        return self.async_abort(reason="cannot_connect")

    async def _finish(self, token: str | None) -> ConfigFlowResult:
        data: dict[str, Any] = {
            CONF_HOST: self._host,
            CONF_PORT: self._port,
            CONF_HOSTS: self._addresses(),
            CONF_TOKEN: token,
        }
        if is_cluster_api(self._info):
            data[CONF_CLUSTER_ID] = str(self._info["cluster_id"])
        if self.source == "reauth":
            return self.async_update_reload_and_abort(self._get_reauth_entry(), data_updates=data)
        title = self._title()
        if is_cluster_api(self._info):
            try:
                settings = await self._api(token).request("GET", "/api/settings")
                name = next(
                    (d.get("value") for d in settings.get("settings") or [] if d.get("key") == "cluster_name"),
                    None,
                )
                title = str(name or title)
            except PolyoramaError:
                pass
        return self.async_create_entry(title=title, data=data)

    def _title(self) -> str:
        if is_cluster_api(self._info):
            n = len(self._info.get("members") or [])
            return "Polyorama" if n <= 1 else f"Polyorama ({n})"
        return self._unit_name()

    def _unit_name(self) -> str:
        name = str(self._info.get("name") or "").strip()
        if name:
            return name
        return f"Polyorama {int(self._info.get('wall', 0)) + 1}"

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return PolyoramaOptionsFlow()


class PolyoramaOptionsFlow(OptionsFlow):
    """Light defaults (plan light-fixtures v3): what a bare light.turn_on gives you. One set per
    cluster entry (the lamp is shared by every wall).

    The agent already ships sane defaults; these let the owner pick their own colour, brightness,
    shape, fade and on/off behavior, so an automation that just calls light.turn_on looks good.
    """

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        coordinator = self.config_entry.runtime_data
        light = (coordinator.data or {}).get("light") or {}
        masks = [str(m.get("id")) for m in light.get("masks") or []] or [DEFAULT_LIGHT_MASK]
        transitions = [str(t) for t in light.get("transitions") or []] or ["fade", "sweep"]
        scenes = [str(s) for s in light.get("scenes") or []]
        opts = self.config_entry.options

        if user_input is not None:
            return self.async_create_entry(data=user_input)

        rgb_default = opts.get(CONF_LIGHT_RGB, DEFAULT_LIGHT_RGB)
        if isinstance(rgb_default, int):
            rgb_default = [(rgb_default >> 16) & 0xFF, (rgb_default >> 8) & 0xFF, rgb_default & 0xFF]

        schema = vol.Schema(
            {
                vol.Optional(
                    CONF_LIGHT_BRIGHTNESS,
                    default=opts.get(CONF_LIGHT_BRIGHTNESS, DEFAULT_LIGHT_BRIGHTNESS),
                ): selector.NumberSelector(
                    selector.NumberSelectorConfig(
                        min=0, max=255, mode=selector.NumberSelectorMode.SLIDER
                    )
                ),
                vol.Optional(CONF_LIGHT_RGB, default=rgb_default): selector.ColorRGBSelector(),
                vol.Optional(
                    CONF_LIGHT_TEMP, default=opts.get(CONF_LIGHT_TEMP, 0)
                ): selector.NumberSelector(
                    selector.NumberSelectorConfig(
                        min=0, max=6500, step=100, mode=selector.NumberSelectorMode.SLIDER
                    )
                ),
                vol.Optional(
                    # A retired mask kept in the options ("glow", the old pool of light): the default.
                    CONF_LIGHT_MASK, default=(lambda m: m if m in masks else DEFAULT_LIGHT_MASK)(opts.get(CONF_LIGHT_MASK, DEFAULT_LIGHT_MASK))
                ): selector.SelectSelector(
                    selector.SelectSelectorConfig(options=masks, mode=selector.SelectSelectorMode.DROPDOWN)
                ),
                vol.Optional(
                    CONF_LIGHT_FADE, default=opts.get(CONF_LIGHT_FADE, DEFAULT_LIGHT_FADE_MS)
                ): selector.NumberSelector(
                    selector.NumberSelectorConfig(
                        min=0, max=MAX_FADE_MS, step=250, mode=selector.NumberSelectorMode.SLIDER
                    )
                ),
                vol.Optional(
                    CONF_LIGHT_TRANSITION,
                    default=opts.get(CONF_LIGHT_TRANSITION, DEFAULT_LIGHT_TRANSITION),
                ): selector.SelectSelector(
                    selector.SelectSelectorConfig(
                        options=transitions, mode=selector.SelectSelectorMode.DROPDOWN
                    )
                ),
                vol.Optional(
                    CONF_LIGHT_ON_BEHAVIOR, default=opts.get(CONF_LIGHT_ON_BEHAVIOR, "light")
                ): selector.SelectSelector(
                    selector.SelectSelectorConfig(
                        options=LIGHT_ON_BEHAVIORS, mode=selector.SelectSelectorMode.DROPDOWN
                    )
                ),
                vol.Optional(
                    CONF_LIGHT_CONTENT, default=opts.get(CONF_LIGHT_CONTENT, "")
                ): selector.SelectSelector(
                    selector.SelectSelectorConfig(
                        options=["", *scenes], mode=selector.SelectSelectorMode.DROPDOWN
                    )
                ),
                vol.Optional(
                    CONF_LIGHT_OFF_BEHAVIOR, default=opts.get(CONF_LIGHT_OFF_BEHAVIOR, "black")
                ): selector.SelectSelector(
                    selector.SelectSelectorConfig(
                        options=LIGHT_OFF_BEHAVIORS, mode=selector.SelectSelectorMode.DROPDOWN
                    )
                ),
            }
        )
        return self.async_show_form(step_id="init", data_schema=schema)

