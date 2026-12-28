# Several projectors, one home

The projectors form one cluster by themselves: they find each other over zeroconf (`_polyorama._tcp`), and a new one is added from the **Members** page of any wall, with the 4-digit code shown on its wall (or the cluster's PIN). There is no master and no vote: every member keeps a full copy of the cluster configuration, a change made anywhere is pushed to the others at once, and every minute the members compare a digest and fetch what they are missing. A projector that was off catches up within seconds of coming back. On a conflict, the newest change of each setting wins.

Every setting has a scope:

| Scope | Settings |
|---|---|
| **Cluster** (set once, every projector) | cluster name, time zone, time server, language, display mode, idle walls and delay, lamp off after idle, what someone entering the room does, ambient level, presets, PIN and paired clients |
| **Cluster, with a per-projector override** | temperature warning / critical thresholds |
| **Per projector** | name, wall position, remote, behaviour on power, picture mode and picture values, projection (front / rear / ceiling), auto keystone |

The time zone changes the launcher's clock at once and the system default for every app from its next start (Android doesn't let an app announce a time-zone change to the whole system). Keystone corners are shown read-only; change them with auto keystone or the projector's own menu, which any wall can open on any projector.

Calls between projectors are signed with a cluster secret (HMAC, time-stamped, never replayed); being on the LAN or having a member's IP address is not enough. Removing a projector rotates the secret, and **Members → New cluster secret** does it on demand.
