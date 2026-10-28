"""Small async client for the Polyorama agent API (REST + Server-Sent Events)."""

from __future__ import annotations

from collections.abc import AsyncIterator
import json
import logging
from typing import Any

import aiohttp

_LOGGER = logging.getLogger(__name__)

REQUEST_TIMEOUT = aiohttp.ClientTimeout(total=10)
# The agent pings every 15 s; three missed pings mean the stream is dead.
STREAM_TIMEOUT = aiohttp.ClientTimeout(total=None, connect=10, sock_read=50)


class PolyoramaError(Exception):
    """Base error."""


class PolyoramaConnectionError(PolyoramaError):
    """The unit can't be reached or answered garbage."""


class PolyoramaAuthError(PolyoramaError):
    """The unit wants a valid token (401), or refused a pairing code / PIN (403)."""


class PolyoramaRefused(PolyoramaError):
    """The unit refused a request on purpose (409/429), e.g. the power safety rules."""


class PolyoramaApi:
    """One address of a projector unit. With a cluster (agent API v2) any member answers for every
    other one: `/api/u/<unit_id>/...` relays a call, `/api/events?scope=cluster` streams them all."""

    def __init__(
        self,
        session: aiohttp.ClientSession,
        host: str,
        port: int,
        token: str | None = None,
    ) -> None:
        self._session = session
        self.host = host
        self.port = port
        self.token = token

    @property
    def base_url(self) -> str:
        return f"http://{self.host}:{self.port}"

    @property
    def address(self) -> str:
        return f"{self.host}:{self.port}"

    async def request(
        self, method: str, path: str, payload: dict[str, Any] | None = None
    ) -> dict[str, Any]:
        """Any API call (used by the cluster coordinator, which adds `/api/u/<unit>` itself)."""
        return await self._request(method, path, payload)

    def _headers(self) -> dict[str, str]:
        return {"Authorization": f"Bearer {self.token}"} if self.token else {}

    async def request_bytes(self, path: str) -> bytes:
        """A binary endpoint (the camera's JPEG still)."""
        try:
            async with self._session.get(
                self.base_url + path, headers=self._headers(), timeout=REQUEST_TIMEOUT
            ) as resp:
                if resp.status in (401, 403):
                    raise PolyoramaAuthError(resp.reason)
                if resp.status >= 400:
                    raise PolyoramaError(f"{path}: HTTP {resp.status}")
                return await resp.read()
        except (aiohttp.ClientError, TimeoutError) as err:
            raise PolyoramaConnectionError(f"{self.host}: {err}") from err

    async def _request(
        self, method: str, path: str, payload: dict[str, Any] | None = None
    ) -> dict[str, Any]:
        try:
            async with self._session.request(
                method,
                self.base_url + path,
                json=payload,
                headers=self._headers(),
                timeout=REQUEST_TIMEOUT,
            ) as resp:
                try:
                    body = await resp.json(content_type=None)
                except (ValueError, aiohttp.ContentTypeError) as err:
                    raise PolyoramaConnectionError(f"{path}: not JSON") from err
                if not isinstance(body, dict):
                    raise PolyoramaConnectionError(f"{path}: unexpected body")
                if resp.status in (401, 403):
                    raise PolyoramaAuthError(body.get("error", resp.reason))
                if resp.status in (409, 429):
                    raise PolyoramaRefused(
                        body.get("result") or body.get("error") or resp.reason
                    )
                if resp.status >= 400:
                    raise PolyoramaError(body.get("error", f"HTTP {resp.status}"))
                return body
        except (aiohttp.ClientError, TimeoutError) as err:
            raise PolyoramaConnectionError(f"{self.host}: {err}") from err

    # ---- reads ----------------------------------------------------------------------------

    async def info(self) -> dict[str, Any]:
        return await self._request("GET", "/api/info")

    async def status(self) -> dict[str, Any]:
        return await self._request("GET", "/api/status")

    async def telemetry(self) -> dict[str, Any]:
        return await self._request("GET", "/api/telemetry")

    async def presets(self) -> dict[str, Any]:
        """{rev, writer, presets: [{id, name, steps}]} (shared by every wall of the cluster)."""
        return await self._request("GET", "/api/presets")

    async def cluster_state(self) -> dict[str, Any]:
        """API v2: {cluster_id, self, members: [{unit_id, name, wall, addr, online, status, telemetry, ...}]}."""
        return await self._request("GET", "/api/cluster/state")

    # ---- commands -------------------------------------------------------------------------

    async def set_power(self, on: bool) -> dict[str, Any]:
        return await self._request("POST", "/api/power", {"state": "wake" if on else "standby"})

    async def identify(self) -> dict[str, Any]:
        return await self._request("POST", "/api/identify")

    async def run_preset(self, preset_id: str) -> dict[str, Any]:
        """Run a preset on every wall (each wall runs its own steps)."""
        return self._check(await self._request("POST", "/api/presets/run", {"id": preset_id}))

    async def cluster_action(self, action: str) -> dict[str, Any]:
        """wake | standby | identify | any action id, on every wall (each applies it to itself)."""
        return self._check(await self._request("POST", "/api/cluster", {"action": action}))

    @staticmethod
    def _check(body: dict[str, Any]) -> dict[str, Any]:
        """A group call answers with one result per wall; refused if no wall did it."""
        results = body.get("results") or []
        if results and not any(r.get("ok") for r in results):
            raise PolyoramaRefused(
                "; ".join(f"{r.get('unit')}: {r.get('result')}" for r in results)
            )
        return body

    async def set_alarm(self, warn_c: int, crit_c: int) -> dict[str, Any]:
        return await self._request("POST", "/api/alarm", {"warn": warn_c, "crit": crit_c})

    # ---- the projector as a lamp (plan light-fixtures v3) ----------------------------------

    async def light(self) -> dict[str, Any]:
        """The current LightState plus the mask/transition/scene catalogue (GET /api/light)."""
        return await self._request("GET", "/api/light")

    async def set_light(self, **fields: Any) -> dict[str, Any]:
        """Set the light (POST /api/light). Only the given fields change; the agent clamps them.

        Fields: on (bool), brightness (0-255), rgb (0xRRGGBB int), temp (K), mask (id),
        fade (ms), transition (fade|sweep|wave), content ("" = plain light, else a scene id).
        """
        payload = {k: v for k, v in fields.items() if v is not None}
        if "on" in payload:
            payload["on"] = "1" if payload["on"] else "0"
        return await self._request("POST", "/api/light", payload)

    # ---- pairing --------------------------------------------------------------------------

    async def pair_start(self, name: str) -> dict[str, Any]:
        """Show a code on the wall. PolyoramaRefused if the wall can't show it."""
        return await self._request("POST", "/api/pair/start", {"name": name})

    async def pair_finish(self, name: str, code: str | None = None, pin: str | None = None) -> str:
        payload: dict[str, Any] = {"name": name}
        if code:
            payload["code"] = code
        if pin:
            payload["pin"] = pin
        body = await self._request("POST", "/api/pair/finish", payload)
        return str(body["token"])

    # ---- events ---------------------------------------------------------------------------

    async def events(self, cluster: bool = False) -> AsyncIterator[tuple[str, dict[str, Any]]]:
        """Yield (event, data) from GET /api/events until the stream ends. [cluster]: every
        member's events, each data being {unit_id, data}."""
        path = "/api/events?scope=cluster" if cluster else "/api/events"
        try:
            async with self._session.get(
                self.base_url + path,
                headers={**self._headers(), "Accept": "text/event-stream"},
                timeout=STREAM_TIMEOUT,
            ) as resp:
                if resp.status != 200:
                    raise PolyoramaConnectionError(f"events: HTTP {resp.status}")
                event = "message"
                data: list[str] = []
                async for raw in resp.content:
                    line = raw.decode("utf-8", "replace").rstrip("\r\n")
                    if not line:
                        if data:
                            try:
                                parsed = json.loads("\n".join(data))
                            except ValueError:
                                _LOGGER.debug("%s: bad event data %s", self.host, data)
                            else:
                                if isinstance(parsed, dict):
                                    yield event, parsed
                        event, data = "message", []
                    elif line.startswith(":"):
                        continue  # ping
                    elif line.startswith("event:"):
                        event = line[6:].strip()
                    elif line.startswith("data:"):
                        data.append(line[5:].lstrip())
        except (aiohttp.ClientError, TimeoutError) as err:
            raise PolyoramaConnectionError(f"{self.host} events: {err}") from err
