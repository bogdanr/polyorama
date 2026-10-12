"""Text settings from the registry: cluster name, time zone, time server, projector name."""

from __future__ import annotations

from homeassistant.components.text import TextEntity
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .coordinator import PolyoramaConfigEntry
from .entity import add_dynamic
from .setting import SettingMixin, setting_entities


async def async_setup_entry(
    hass: HomeAssistant,
    entry: PolyoramaConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    add_dynamic(entry, async_add_entities, setting_entities({"text", "tz", "host"}, SettingText))


class SettingText(SettingMixin, TextEntity):
    @property
    def native_min(self) -> int:
        return int(self.defn.get("min") or 0) if self.defn.get("type") == "text" else 0

    @property
    def native_max(self) -> int:
        return int(self.defn.get("max") or 253) if self.defn.get("type") == "text" else 253

    @property
    def native_value(self) -> str | None:
        return self.setting_value

    async def async_set_value(self, value: str) -> None:
        await self.set_setting(value.strip())
