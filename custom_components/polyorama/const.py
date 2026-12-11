"""Constants for the Polyorama integration."""

from __future__ import annotations

from datetime import timedelta

DOMAIN = "polyorama"
MANUFACTURER = "Polyorama"

DEFAULT_PORT = 8400

# The agent's API versions this integration understands (agent: GET /api/info -> api_version).
# v1: one unit per config entry; v2: clusters (one entry for every member, cluster plan C7).
API_VERSION_MIN = 1
API_VERSION_MAX = 2
API_VERSION_CLUSTER = 2

# Slow resync poll; skipped while the event stream delivers telemetry.
POLL_INTERVAL = timedelta(seconds=60)
# Telemetry arrives every 15 s while awake; HA keeps one state per minute (power and alarm
# changes are pushed at once). Keeps the recorder small.
TELEMETRY_MIN_INTERVAL = 60.0

CONF_TOKEN = "token"
# Cluster entries (VERSION 2): the cluster id (also the entry's unique id) and every member's
# "ip:port", in failover order. A v1 agent's entry has no cluster id and one address.
CONF_CLUSTER_ID = "cluster_id"
CONF_HOSTS = "hosts"
# Set by the v1 -> v2 migration on an entry whose cluster already has an entry: setup moves its
# devices/entities there and removes it.
CONF_MERGE_INTO = "merge_into"
CLIENT_NAME = "Home Assistant"

# Fired on the HA bus when a wall loses / gets back its connection (plan connection-diagnostics 4.3):
# data unit_id, name, wall, kind, state (open|closed), cause, duration_s, reported_by, rssi_dbm,
# router_rtt_ms, router_loss_pct. Each wall that saw the drop reports it (`reported_by`).
EVENT_CONNECTION = "polyorama_connection"

# Settings from the agent's registry (GET /api/settings) that HA shows as config entities.
# Names come from translations (`set_<key>`); other keys get their key as name.
# Retired settings (settings cleanup v1): `ambient` (fixed frame rate, thermal step-down) and
# `remote` (always shared). Older agents still list them during a rollout: skip them, and setup
# removes the entities HA created for them before.
# Lamp plan 2026-10-18: `kinect_presence_wake` / `kinect_presence_off_min` became the cluster's
# `presence_on` and `standby_idle_min` (the lamp auto-off).
SETTINGS_RETIRED = {"ambient", "remote", "kinect_presence_wake", "kinect_presence_off_min"}
# Kinect lab settings live on the web UI's Kinect page; no HA entities until plan kinect-lab 6.3.
SETTINGS_SKIPPED: set[str] = set(SETTINGS_RETIRED) | {
    "kinect_enabled", "kinect_tilt", "kinect_exp_people", "kinect_exp_posture", "kinect_exp_walls",
    "kinect_interactive", "kinect_costume_all", "kinect_gestures", "kinect_presence",
}
# Retired sensors (status page v1): CPU and GPU track within a degree, so one `temperature` (the
# hotter of the two) and one `max_temperature` replace them; setup removes the old entities.
SENSORS_RETIRED = {"cpu_temperature", "gpu_temperature", "max_cpu_temperature"}
SETTINGS_TRANSLATED = {
    "cluster_name", "tz", "ntp_host", "lang", "display", "menu_bar", "idle", "idle_min", "standby_idle_min", "presence_on", "presence_max_light",
    "alarm_warn_c", "alarm_crit_c", "name", "wall", "power_on", "pic_mode",
    "brightness", "contrast", "saturation", "hue", "sharpness", "color_temp", "mirror",
    "auto_keystone", "room_detect", "light_edge", "light_boost", "lamp_sun_style", "lamp_moon_phase",
    "net_diag", "net_diag_corner", "camera_nvr",
}

KEY_EVENT_TYPES = [
    "up",
    "down",
    "left",
    "right",
    "ok",
    "back",
    "menu",
    "home",
    "play_pause",
    "next_wall",
    "other",
]

# ---- The projector as a lamp (plan light-fixtures v3) --------------------------------------
# Options for a bare light.turn_on (config entry options). The agent already has sane defaults;
# these let the owner pick their own. Kept in sync with core LightState.
CONF_LIGHT_BRIGHTNESS = "light_brightness"
CONF_LIGHT_RGB = "light_rgb"
CONF_LIGHT_TEMP = "light_temp_k"
CONF_LIGHT_MASK = "light_mask"
CONF_LIGHT_FADE = "light_fade_ms"
CONF_LIGHT_TRANSITION = "light_transition"
CONF_LIGHT_CONTENT = "light_content"  # "" = plain shaped light, else a light-capable scene id
CONF_LIGHT_ON_BEHAVIOR = "light_on_behavior"  # "light" = plain shaped light, "content" = the scene
CONF_LIGHT_OFF_BEHAVIOR = "light_off_behavior"  # "black" = dark wall, "standby" = lamp off

LIGHT_ON_BEHAVIORS = ["light", "content"]
LIGHT_OFF_BEHAVIORS = ["black", "standby"]

# Mirrors of the agent's defaults (core/light/LightState.kt), used when an option is unset.
DEFAULT_LIGHT_BRIGHTNESS = 255
DEFAULT_LIGHT_RGB = 0xFFFFFF
OLD_LIGHT_RGB = 0xFFB54A  # the default before 2026-11-28 (an amber glow at 200)
DEFAULT_LIGHT_MASK = "flood"
DEFAULT_LIGHT_FADE_MS = 1200
DEFAULT_LIGHT_TRANSITION = "fade"
MAX_FADE_MS = 5000
