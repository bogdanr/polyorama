"""One coordinator per cluster (cluster plan C7.2): any member answers for all of them.

Reads `GET /api/cluster/state` and the cluster event stream (`/api/events?scope=cluster`) from one
*active* address; when it stops answering, the next address of the list takes over (ordered
failover). Per-unit commands go through the active node's relay (`/api/u/<unit_id>/...`). The
address list follows the cluster's member list (DHCP moves included) and is saved in the entry.

A v1 agent (no cluster endpoints) runs in one-unit mode: the same data shape with one member.
"""

from __future__ import annotations

import asyncio
from collections.abc import Callable
import logging
import time
from typing import Any

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.update_coordinator import DataUpdateCoordinator, UpdateFailed

from .api import PolyoramaApi, PolyoramaAuthError, PolyoramaConnectionError, PolyoramaError
from .const import (
    API_VERSION_CLUSTER,
    CONF_CLUSTER_ID,
    CONF_HOSTS,
    CONF_TOKEN,
    DEFAULT_PORT,
    DOMAIN,
    EVENT_CONNECTION,
    POLL_INTERVAL,
    TELEMETRY_MIN_INTERVAL,
)

_LOGGER = logging.getLogger(__name__)

BACKOFF_MIN = 1.0
BACKOFF_MAX = 30.0
# A `settings` event reloads every member's settings once things are quiet again.
SETTINGS_DEBOUNCE_S = 1.5

type PolyoramaConfigEntry = ConfigEntry[PolyoramaCoordinator]


def adult_sig(a: dict[str, Any]) -> tuple[Any, ...]:
    """What of the adult state is worth an HA state write."""
    s = a.get("state") or {}
    return (
        a.get("unlocked"), a.get("running"), a.get("ha_unlock"), s.get("phase"), s.get("touch"),
        s.get("people"), s.get("kid_blackout"), int(s.get("level_pct") or 0) // 5,
    )


def split_address(addr: str) -> tuple[str, int]:
    host, _, port = addr.strip().rpartition(":")
    if not host or not port.isdigit():
        return addr.strip(), DEFAULT_PORT
    return host, int(port)


def entry_addresses(data: dict[str, Any]) -> list[str]:
    """The entry's addresses in failover order (v1 entries: just host:port)."""
    hosts = [str(h) for h in data.get(CONF_HOSTS) or [] if h]
    if data.get("host"):
        hosts.insert(0, f"{data['host']}:{data.get('port', DEFAULT_PORT)}")
    return list(dict.fromkeys(hosts))


def is_cluster_api(info: dict[str, Any]) -> bool:
    return int(info.get("api_version", 0)) >= API_VERSION_CLUSTER and bool(info.get("cluster_id"))


class PolyoramaCoordinator(DataUpdateCoordinator[dict[str, Any]]):
    """data = {
        "cluster_id": str | None, "self": unit id of the active node,
        "members": {unit_id: {unit_id, name, wall, addr, online, status, telemetry, ...}},
        "presets": {...}, "settings": {unit_id: GET /api/settings of that unit},
    }"""

    config_entry: PolyoramaConfigEntry

    def __init__(self, hass: HomeAssistant, entry: PolyoramaConfigEntry) -> None:
        super().__init__(
            hass,
            _LOGGER,
            config_entry=entry,
            name=f"{DOMAIN} {entry.title}",
            update_interval=POLL_INTERVAL,
        )
        self._session = async_get_clientsession(hass)
        self._token: str | None = entry.data.get(CONF_TOKEN)
        self.apis: list[PolyoramaApi] = [
            PolyoramaApi(self._session, *split_address(a), self._token)
            for a in entry_addresses(dict(entry.data))
        ]
        self.active = 0
        self.cluster_id: str | None = entry.data.get(CONF_CLUSTER_ID)
        self.clustered = bool(self.cluster_id)
        self.stream_connected = False
        self.last_preset: str | None = None
        self._last_stream_telemetry = 0.0
        self._last_pushed: dict[str, float] = {}
        self._key_listeners: list[Callable[[str, str, dict[str, Any]], None]] = []
        self._kinect_listeners: list[Callable[[str, str, dict[str, Any]], None]] = []
        self._settings_timer: asyncio.TimerHandle | None = None

    # ---- addresses and failover -------------------------------------------------------------

    @property
    def api(self) -> PolyoramaApi:
        return self.apis[self.active]

    def _order(self) -> list[int]:
        n = len(self.apis)
        return [(self.active + i) % n for i in range(n)]

    async def call(
        self,
        method: str,
        path: str,
        payload: dict[str, Any] | None = None,
        unit: str | None = None,
    ) -> dict[str, Any]:
        """[path] on the active node, or the next one that answers. [unit]: run it on that member,
        relayed by the node (a node handles its own unit id directly)."""
        if unit and self.clustered:
            path = f"/api/u/{unit}{path}"
        last: PolyoramaError | None = None
        for i in self._order():
            try:
                body = await self.apis[i].request(method, path, payload)
            except PolyoramaConnectionError as err:
                last = err
                continue
            if i != self.active:
                _LOGGER.info("%s: now talking to %s", self.config_entry.title, self.apis[i].address)
                self.active = i
            return body
        raise last or PolyoramaConnectionError("no address")

    async def call_bytes(self, path: str, unit: str | None = None) -> bytes:
        """[path] as bytes (the camera's JPEG still), relayed like [call]."""
        if unit and self.clustered:
            path = f"/api/u/{unit}{path}"
        last: PolyoramaError | None = None
        for i in self._order():
            try:
                return await self.apis[i].request_bytes(path)
            except PolyoramaConnectionError as err:
                last = err
                continue
        raise last or PolyoramaConnectionError("no address")

    @callback
    def _follow_members(self, members: list[dict[str, Any]]) -> None:
        """Keep the address list equal to the cluster's members (DHCP moves, joins, removals)."""
        addrs = []
        for m in sorted(members, key=lambda m: (m.get("wall", 99), str(m.get("unit_id")))):
            a = str(m.get("addr") or "")
            if a:
                addrs.append(a if ":" in a else f"{a}:{DEFAULT_PORT}")
        if not addrs or sorted(addrs) == sorted(a.address for a in self.apis):
            return
        active = self.api.address
        self.apis = [PolyoramaApi(self._session, *split_address(a), self._token) for a in addrs]
        self.active = addrs.index(active) if active in addrs else 0
        _LOGGER.info("%s: member addresses now %s", self.config_entry.title, ", ".join(addrs))
        host, port = split_address(self.api.address)
        self.hass.config_entries.async_update_entry(
            self.config_entry,
            data={**self.config_entry.data, CONF_HOSTS: addrs, "host": host, "port": port},
        )

    # ---- polling (initial load, resync, failover) ---------------------------------------------

    async def _async_update_data(self) -> dict[str, Any]:
        if (
            self.data is not None
            and self.stream_connected
            and time.monotonic() - self._last_stream_telemetry < 2 * POLL_INTERVAL.total_seconds()
        ):
            return self.data
        try:
            data = await (self._fetch_cluster() if self.clustered else self._fetch_single())
            data["presets"] = await self._presets()
            data["light"] = await self._light()
            data["adult"] = await self._adult()
            data["settings"] = await self._fetch_settings(data)
        except PolyoramaAuthError as err:
            raise UpdateFailed(f"auth: {err}") from err
        except PolyoramaError as err:
            raise UpdateFailed(str(err)) from err
        return data

    async def _fetch_cluster(self) -> dict[str, Any]:
        st = await self.call("GET", "/api/cluster/state")
        members = {str(m["unit_id"]): m for m in st.get("members") or [] if m.get("unit_id")}
        self._follow_members(list(members.values()))
        if st.get("cluster_id") and st["cluster_id"] != self.cluster_id:
            _LOGGER.warning(
                "%s: %s answers for cluster %s, not %s",
                self.config_entry.title, self.api.address, st["cluster_id"], self.cluster_id,
            )
        return {"cluster_id": self.cluster_id, "self": st.get("self"), "members": members}

    async def _fetch_single(self) -> dict[str, Any]:
        """v1 agent: one unit, shaped like a cluster of one."""
        info = await self.call("GET", "/api/info")
        uid = str(info.get("unit_id") or self.config_entry.unique_id or "")
        status = await self.call("GET", "/api/status")
        telemetry = await self.call("GET", "/api/telemetry")
        member = {
            "unit_id": uid, "name": info.get("name"), "wall": info.get("wall", 0),
            "addr": self.api.address, "online": True, "self": True,
            "status": status, "telemetry": telemetry,
        }
        return {"cluster_id": None, "self": uid, "members": {uid: member}}

    async def _presets(self) -> dict[str, Any]:
        """Older agents have no /api/presets: keep working without presets."""
        try:
            return await self.call("GET", "/api/presets")
        except PolyoramaAuthError:
            raise
        except PolyoramaError:
            return (self.data or {}).get("presets") or {"presets": []}

    async def _light(self) -> dict[str, Any]:
        """The shared lamp (plan light-fixtures v3); agents without /api/light: no lamp."""
        try:
            return await self.call("GET", "/api/light")
        except PolyoramaAuthError:
            raise
        except PolyoramaError:
            return (self.data or {}).get("light") or {}

    async def _adult(self) -> dict[str, Any]:
        """The adult section (adult plan v2): lock, running scene, Crescendo reading. Shared by
        the cluster (one lock, one running scene). Agents without it: empty."""
        try:
            return await self.call("GET", "/api/adult")
        except PolyoramaAuthError:
            raise
        except PolyoramaError:
            return (self.data or {}).get("adult") or {}

    async def adult_call(self, payload: dict[str, Any], path: str = "/api/adult") -> None:
        """POST to the adult API on the active node; an answer with the adult state is shown."""
        body = await self.call("POST", path, payload)
        if self.data is not None and isinstance(body, dict) and "unlocked" in body:
            self.async_set_updated_data({**self.data, "adult": body})
        else:
            self.hass.async_create_task(self.async_request_refresh())

    async def set_light(self, fields: dict[str, Any]) -> None:
        """POST /api/light on the active node (the state is replicated to every wall). Only the
        given fields change; the agent clamps them. The answer is the new light: shown at once."""
        payload = {k: v for k, v in fields.items() if v is not None}
        if "on" in payload:
            payload["on"] = "1" if payload["on"] else "0"
        body = await self.call("POST", "/api/light", payload)
        if self.data is not None and isinstance(body, dict) and "on" in body:
            self.async_set_updated_data({**self.data, "light": body})

    async def _fetch_settings(self, data: dict[str, Any]) -> dict[str, Any]:
        """GET /api/settings of every online member (relayed); v1 agents have none."""
        if not self.clustered:
            return {}
        out: dict[str, Any] = dict((self.data or {}).get("settings") or {})
        members = data.get("members") or {}
        online = [u for u, m in members.items() if m.get("online") or u == data.get("self")]

        async def one(uid: str) -> None:
            try:
                out[uid] = await self.call("GET", "/api/settings", unit=uid)
            except PolyoramaError as err:
                _LOGGER.debug("%s: settings of %s: %s", self.config_entry.title, uid, err)

        await asyncio.gather(*(one(u) for u in online))
        for gone in set(out) - set(members):
            out.pop(gone, None)
        return out

    @callback
    def schedule_settings(self) -> None:
        """Reload every member's settings soon (after a change, from HA or anywhere else)."""
        if self._settings_timer is not None:
            self._settings_timer.cancel()
        self._settings_timer = self.hass.loop.call_later(
            SETTINGS_DEBOUNCE_S,
            lambda: self.config_entry.async_create_background_task(
                self.hass, self._reload_settings(), "polyorama settings"
            ),
        )

    @callback
    def apply_settings(self, unit: str | None, body: Any) -> None:
        """A POST /api/settings answers with that unit's settings: show them at once. A cluster-wide
        change also changes the other members' effective values: reload theirs soon."""
        if self.data is None:
            return
        uid = unit or self.data.get("self")
        if uid and isinstance(body, dict) and isinstance(body.get("settings"), list):
            settings = {**(self.data.get("settings") or {}), uid: body}
            self.async_set_updated_data({**self.data, "settings": settings})
        if not unit:
            self.schedule_settings()

    async def _reload_settings(self) -> None:
        self._settings_timer = None
        if self.data is None:
            return
        settings = await self._fetch_settings(self.data)
        if self.data is not None:
            self.async_set_updated_data({**self.data, "settings": settings})

    async def async_shutdown(self) -> None:
        if self._settings_timer is not None:
            self._settings_timer.cancel()
        await super().async_shutdown()

    # ---- what entities read -------------------------------------------------------------------

    def members(self) -> dict[str, dict[str, Any]]:
        return (self.data or {}).get("members") or {}

    def member(self, unit: str) -> dict[str, Any]:
        return self.members().get(unit) or {}

    def online(self, unit: str) -> bool:
        m = self.member(unit)
        return bool(m) and (bool(m.get("online")) or unit == (self.data or {}).get("self"))

    def net(self, unit: str) -> dict[str, Any]:
        """How [unit] last described its own connection (`net`, plan connection-diagnostics 4.2).
        Kept by the node HA talks to while the unit is unreachable."""
        return self.member(unit).get("net") or {}

    def seen_by_others(self, unit: str) -> dict[str, Any] | None:
        """How the walls that still answer see [unit]: the first other member's `net.peers` entry."""
        for uid, m in self.members().items():
            if uid == unit:
                continue
            for p in (m.get("net") or {}).get("peers") or []:
                if p.get("unit_id") == unit:
                    return {"by": str(m.get("name") or uid), **p}
        return None

    def settings(self, unit: str) -> list[dict[str, Any]]:
        return (((self.data or {}).get("settings") or {}).get(unit) or {}).get("settings") or []

    def cluster_settings(self) -> list[dict[str, Any]]:
        """Cluster-wide definitions (scope cluster / inherit) as the active node has them."""
        s = (self.data or {}).get("settings") or {}
        src = s.get((self.data or {}).get("self") or "") or next(iter(s.values()), {})
        return [d for d in (src.get("settings") or []) if d.get("scope") in ("cluster", "inherit")]

    # ---- event stream -------------------------------------------------------------------------

    async def async_run_stream(self) -> None:
        """Runs for the life of the config entry (background task): one stream, from any node."""
        backoff = BACKOFF_MIN
        while True:
            api = self.api
            try:
                async for event, data in api.events(cluster=self.clustered):
                    if not self.stream_connected:
                        self.stream_connected = True
                        backoff = BACKOFF_MIN
                        _LOGGER.debug("%s: event stream from %s", self.config_entry.title, api.address)
                    if self.clustered:
                        self._on_event(event, str(data.get("unit_id") or ""), data.get("data"))
                    else:
                        self._on_event(event, (self.data or {}).get("self") or "", data)
            except asyncio.CancelledError:
                raise
            except PolyoramaError as err:
                _LOGGER.debug("%s: event stream %s: %s", self.config_entry.title, api.address, err)
            except Exception:  # noqa: BLE001 - keep the loop alive whatever the unit sends
                _LOGGER.exception("%s: event stream failed", self.config_entry.title)
            was = self.stream_connected
            self.stream_connected = False
            # Failover: the refresh walks the address list and keeps the first node that answers
            # (the next stream uses it); with no node left, every entity becomes unavailable.
            await self.async_refresh()
            await asyncio.sleep(BACKOFF_MIN if was else backoff)
            backoff = min(backoff * 2, BACKOFF_MAX)

    @callback
    def _on_event(self, event: str, unit: str, data: Any) -> None:
        if self.data is None or not isinstance(data, dict):
            return
        members = dict(self.members())
        now = time.monotonic()

        def put(uid: str, m: dict[str, Any], push: bool = True) -> None:
            members[uid] = m
            new = {**self.data, "members": members}
            if push:
                self._last_pushed[uid] = now
                self.async_set_updated_data(new)
            else:
                self.data = new  # newest values without writing states (keeps the recorder small)

        m = dict(members.get(unit) or {})
        if event == "status" and m:
            m["status"] = data
            put(unit, m)
        elif event == "telemetry" and m:
            self._last_stream_telemetry = now
            old = m.get("telemetry") or {}
            m["telemetry"] = data
            urgent = old.get("power") != data.get("power") or (old.get("alarm") or {}).get(
                "level"
            ) != (data.get("alarm") or {}).get("level")
            put(unit, m, urgent or now - self._last_pushed.get(unit, 0) >= TELEMETRY_MIN_INTERVAL)
        elif event in ("power", "alarm") and m:
            tel = dict(m.get("telemetry") or {})
            if event == "power":
                tel["power"] = {**(tel.get("power") or {}), **data}
            else:
                tel["alarm"] = {
                    **(tel.get("alarm") or {}),
                    **{k: v for k, v in data.items() if k in ("level", "warn_c", "crit_c")},
                }
            m["telemetry"] = tel
            put(unit, m)
        elif event == "guard" and m:
            status = dict(m.get("status") or {})
            status["guard"] = {**(status.get("guard") or {}), **data}
            m["status"] = status
            put(unit, m)
        elif event == "member":
            uid = str(data.get("unit_id") or unit)
            if uid in members and "online" in data:
                put(uid, {**members[uid], "online": bool(data["online"])})
                if data["online"]:
                    self.schedule_settings()
        elif event == "members":
            # Someone joined or left: members, addresses and devices follow on the next refresh.
            self.hass.async_create_task(self.async_refresh())
        elif event == "launcher" and m:
            if (m.get("name"), m.get("wall")) != (data.get("name", m.get("name")), data.get("wall", m.get("wall"))):
                m["name"], m["wall"] = data.get("name", m.get("name")), data.get("wall", m.get("wall"))
                put(unit, m)
        elif event == "settings":
            self.schedule_settings()
        elif event == "presets":
            self.async_set_updated_data({**self.data, "presets": data})
        elif event == "light":
            # The lamp changed (HA, web UI or the on-wall menu); every wall announces the same
            # shared state, so only a real change is written.
            light = {**(self.data.get("light") or {}), **data}
            if light != self.data.get("light"):
                self.async_set_updated_data({**self.data, "light": light})
        elif event == "adult":
            # Every wall announces the shared adult state; write only real changes (the level in
            # 5 % steps) so the recorder stays small during a long Crescendo.
            if adult_sig(self.data.get("adult") or {}) != adult_sig(data):
                self.async_set_updated_data({**self.data, "adult": data})
            else:
                self.data = {**self.data, "adult": data}
        elif event == "preset":
            self.last_preset = str(data.get("name") or data.get("id") or "")
            self.async_set_updated_data(self.data)
        elif event == "kinect_presence" and m:
            # Kinect presence (plan kinect-interactive 7.3): kept next to the member's Kinect summary.
            kin = dict(m.get("kinect") or {})
            kin["presence"] = {"present": bool(data.get("present")), "count": int(data.get("count") or 0)}
            m["kinect"] = kin
            put(unit, m)
        elif event == "net" and m:
            # Connection state (plan connection-diagnostics 4.2): written only when the diagnosis
            # changes, the 5 s refreshes during a problem just update the data.
            old = m.get("net") or {}
            m["net"] = data

            def sig(n: dict[str, Any]) -> Any:
                return (n.get("self"), (n.get("problem") or {}).get("kind"),
                        tuple((p.get("unit_id"), p.get("state")) for p in n.get("peers") or []))

            put(unit, m, sig(old) != sig(data))
        elif event == "net_incident":
            # One drop opened or closed: an HA event to build notifications on.
            if not data.get("simulated"):
                self.hass.bus.async_fire(
                    EVENT_CONNECTION,
                    {
                        "reported_by": unit,
                        "unit_id": unit if data.get("self") else self._unit_of_wall(data.get("wall")),
                        "name": data.get("name"),
                        "wall": data.get("wall"),
                        "kind": data.get("kind"),
                        "state": "closed" if data.get("end_ms") else "open",
                        "cause": data.get("cause"),
                        "duration_s": data.get("duration_s"),
                        "rssi_dbm": data.get("rssi_dbm"),
                        "router_rtt_ms": data.get("router_rtt_ms"),
                        "router_loss_pct": data.get("router_loss_pct"),
                    },
                )
        elif event in ("kinect_motion", "kinect_person", "kinect_fall"):
            # Detection is the unit's (plan kinect-nvr-camera 3.3), so these arrive whether or not
            # an NVR is configured. Kept next to the member's Kinect summary for the entities.
            if m:
                kin = dict(m.get("kinect") or {})
                if event == "kinect_motion":
                    kin["motion"] = {**(kin.get("motion") or {}), "on": bool(data.get("on"))}
                elif event == "kinect_person":
                    kin["person"] = {"on": bool(data.get("on")), "count": int(data.get("count") or 0)}
                else:
                    kin["fall"] = {"on": bool(data.get("on")), "person": data.get("person")}
                m["kinect"] = kin
                put(unit, m)
            for listener in list(self._kinect_listeners):
                listener(unit, event, data)
        elif event == "key":
            for listener in list(self._key_listeners):
                listener(unit, str(data.get("key", "")), data)

    def _unit_of_wall(self, wall: Any) -> str | None:
        for uid, m in self.members().items():
            if m.get("wall") == wall:
                return uid
        return None

    @callback
    def add_key_listener(
        self, listener: Callable[[str, str, dict[str, Any]], None]
    ) -> Callable[[], None]:
        self._key_listeners.append(listener)

        def remove() -> None:
            self._key_listeners.remove(listener)

        return remove

    @callback
    def add_kinect_listener(
        self, listener: Callable[[str, str, dict[str, Any]], None]
    ) -> Callable[[], None]:
        """Kinect detection transitions (`kinect_motion`, `kinect_person`, `kinect_fall`)."""
        self._kinect_listeners.append(listener)

        def remove() -> None:
            self._kinect_listeners.remove(listener)

        return remove
