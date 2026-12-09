# Ad Shield – notes for Claude

On-phone DNS ad blocker for Android (Kotlin, no AndroidX, no dependencies). The owner is a non-coder on
a POCO F6 Pro (HyperOS 3, Android 16): explain manual steps plainly, Xiaomi-specific.

## Why it exists (owner's choices, 2026-11-22)

- Replaces paid Control D. Free DNS services were rejected because they can impose limits, so the
  blocking must happen on the phone.
- Three modes: **Ad block only** (zero-overhead local DNS blocking), **Ad block + VPN**, and **VPN only**
  (powered by embedded `sing-box` v1.14.8 `libbox.aar` + RiseupVPN OpenVPN endpoints, auto-probed fastest-first).
- True OLED dark mode (`#000000`) selectable via **Settings → Appearance** (`ThemeMode`).
- The permanent notification can be hidden (Settings → Notification).

## Build

No local Java/Android SDK. Edit → commit → push → GitHub Actions:
1. `build`: `tools/fetch_lists.py` bundles today's lists, unit tests (including the real lists against
   `app/src/test/resources`), signed APK.
2. `emulator-test` (API 30 and 36): that same signed APK, plus `fakevpn` as the other VPN. About 30 min.
3. `publish`, on main only, if both pass → `.../releases/latest/download/Ad-Shield.apk`.

Same signing key and secrets as the owner's other apps; never regenerate the key.

## How it fits together

- Keep `useLegacyPackaging = true` for `jniLibs` so `libbox.so` stays compressed inside the APK (~40 MB instead of 130 MB).
- `TunnelService` (`VpnService`) opens both the light `Ad block` TUN (`open()`) and the full `sing-box` TUN (`openVpn()`, `10.111.222.1/30`). Keep `10.111.222.1` so `NetworkWatch.otherVpnActive()` recognizes Ad Shield's own tunnel.
- `ShieldService` is still separate from `TunnelService` so Android restarts it after process death.
- `Tunnel` → `core/Resolver` (with CNAME-block caching & in-flight coalescing) → `core/Policy` (my rules → never-block names → lists) → `Upstream` (DoT port 853 with pooled TLS sockets → DoH → network DNS, unless Strict encrypted).
- `core/Handover` decides when the VPN slot may be taken. `NetworkWatch` spots other VPNs.
- `Filters` holds the lists as sorted hashes (`core/RuleList`) and updates them (`pro`, `proplus`, `adguard`, optional `xiaomi` & `threat`).
- `ShieldTileService` provides a Quick Settings tile to toggle/pause/resume.

## Rules that must hold

- **Never call `VpnService.prepare` while another VPN is on or may be connecting.** With earlier consent
  it silently disconnects that VPN. Check `NetworkWatch.otherVpnActive` first.
- Detect other VPNs with `allNetworks`: a callback alone misses split-tunnel VPNs before API 31.
- **Never take the upstream network from `registerDefaultNetworkCallback`**: Android hands a VPN's maker
  its own VPN there, so lookups loop into the tunnel (EPERM). Use `NetworkWatch.realNetwork`.
- `onRevoke` must not call super (it stops the service).
- **Don't merge `TunnelService` into `ShieldService`**: Android doesn't restart a killed service that
  holds the tunnel (it unbinds before handling the death). The e2e check "blocks again after being
  killed" covers it.
- Keep `allowFamily` for both families (otherwise IPv6 is cut off) and `setMetered(false)`.
- Keep `SUPPORTS_ALWAYS_ON` false: always-on would stop the owner's VPN connecting.
- The service type stays `specialUse`: `systemExempted` fails while another app holds the slot.
- Names looked up are never written to storage, logs or the report.
- **The app can't hide the foreground notification itself.** NotificationManagerService raises an
  app-lowered channel back to LOW. Only the owner's switch sticks, and only after the notification has
  appeared once (`isUserVisibleTaskShown`), hence "turn on first". So keep the channel IDs `status` and
  `problems`, and don't replace this with an in-app toggle.
- Everything must work with the notification hidden: most of the e2e run from `hide_notification` on
  does so.

## Network gotchas (owner's ISP, e& UAE)

- Plain port-53 DNS to any address is answered by the ISP, so "use server X on port 53" silently does nothing.
- 1.1.1.1 HTTPS/TLS fails its certificate check there. Quad9 DoH needs HTTP/2, which HttpsURLConnection
  doesn't speak. Working: 8.8.8.8, 8.8.4.4, 94.140.14.140. The network's own DNS is the last resort.

## Known limits

- Ads served from the app's own domains (YouTube, Instagram, Facebook, TikTok) can't be blocked by DNS.
- Apps with their own encrypted DNS, and any Private DNS hostname, go around it (the latter is warned about).
