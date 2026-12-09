# Ad Shield

Blocks ads and trackers in all apps on Android, using lists stored on the phone. No account, no
subscription and no lookup quota.

**Download:** https://github.com/galibuddinahmed-create/ad-shield/releases/latest/download/Ad-Shield.apk
(sign in to GitHub in the phone's browser first, as the repo is private)

## Set up

1. In the phone's Settings, search for **Private DNS** and set it to **Off**.
2. Install and open Ad Shield, tap **Turn on**, then **OK** on Android's connection box.
3. Do the items under **To do** in the app (background use, and Autostart on Xiaomi).
4. Don't set any VPN to "Always-on".

## Using your own VPN (or the built-in test VPN)

Switch between **Ad block**, **Ad block + VPN**, and **VPN only** right on the main screen (powered by [RiseupVPN](https://riseup.net/vpn) via `sing-box`, with automatic fastest-server selection across Amsterdam, Paris, Montreal, and Miami).

If you connect your own separate VPN app while in **Ad block** mode, Ad Shield pauses automatically and comes back about 30 seconds after you disconnect it.

## True OLED Dark Mode

Go to **Settings → Appearance** to pick **Follow phone**, **True OLED** (`#000000` pure black), or **Light**.

## Hiding the notification

With Ad Shield on, go to **Settings → Notification → Hide notification**, switch it off on the screen
that opens and press Back. Blocking carries on, and you still get an alert if it stops working.
Android's small VPN key icon can't be hidden.

## When an app stops working

Open the app, then Ad Shield → **What was blocked** → tap the top red name → **Always allow** (or allow the parent domain). For apps that don't like DNS blocking at all, go to **Settings → Excluded apps** and check the app.

## Quick Settings tile & extra lists

You can add **Ad Shield** to your phone's Quick Settings shade to pause or resume in one tap (even with the notification hidden). Under **Settings → Extra protection**, you can also turn on Xiaomi tracker blocking and HaGeZi's malware/scam list.

## What it can't block

Ads inside YouTube, Instagram, Facebook and TikTok, which come from the same addresses as the content.

## Credits

Blocklists: [HaGeZi DNS Blocklists](https://github.com/hagezi/dns-blocklists) and the
[AdGuard DNS filter](https://github.com/AdguardTeam/AdGuardSDNSFilter), both GPL-3.0.
