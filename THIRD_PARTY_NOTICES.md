# Third-Party Notices & Protocol Research Credits

FujiTransfer is an independent open-source project not affiliated with or endorsed by FUJIFILM Corporation.

Protocol behavior, GATT UUIDs, PTP/IP opcodes, and MakerNote tag mappings draw on community research from the following MIT / LGPL / public-documentation projects:

1. **FujiLink** (`clearmingxi/FujiLink`, MIT License) — Android Kotlin/Compose architecture, ReadOnlyPtp/Gatt firewall patterns, X-T30 III hardware behaviors, `.part` resume semantics.
2. **FujiKit** (`maam00/fujikit`, MIT License) — `FUJIFILM-PROTOCOL.md` reference, Basic vs. 1.30+ Secure BLE pairing details, `GetObjectInfo` handle priming, `DateCreated` placeholder fallback, MakerNote `0x1401`/`0x1003` film simulation tables.
3. **fuji-bridge** (`Th0rgal/fuji-bridge`, MIT License) — 512-byte offset alignment, JPEG+RAF pair grouping, `WifiNetworkSpecifier` binding, X100VI fw 1.31/1.32 Secure BLE observations.
4. **libfuji** (`petabyt/libfuji`, MIT License) — Fujifilm PTP/IP packet framing, `0x9050`/`0x9053`/`0x9054`/`0x9055` gallery setup, `D226`/`D227` original-size mode.
5. **fffw** (`tiredboffin/fffw`, MIT License) — BLE GATT service & characteristic tables across Fujifilm firmware generations.
6. **furble** (`gkoh/furble`, MIT License) — `0x04D8` BLE manufacturer advertisement formats & `f557d96b` status echo.
7. **Fudge** (`petabyt/fudge`, GPL-3.0) — Inspiration for open-source Android Fujifilm transfer alternatives (no GPL code is copied; FujiTransfer is clean-room Kotlin under MIT).
