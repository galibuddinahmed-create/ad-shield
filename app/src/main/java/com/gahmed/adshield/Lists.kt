package com.gahmed.adshield

/** [asset] is put in the APK by tools/fetch_lists.py. [urls] are tried in order for updates. */
enum class ListSource(val id: String, val title: String, val minimum: Int, val urls: List<String>) {
    PRO(
        "pro", "HaGeZi Pro", 100_000,
        listOf(
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/pro-onlydomains.txt",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro-onlydomains.txt",
            "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/pro-onlydomains.txt",
        ),
    ),
    PRO_PLUS(
        "proplus", "HaGeZi Pro++", 100_000,
        listOf(
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/pro.plus-onlydomains.txt",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro.plus-onlydomains.txt",
            "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/pro.plus-onlydomains.txt",
        ),
    ),
    ADGUARD(
        "adguard", "AdGuard DNS filter", 50_000,
        listOf(
            "https://adguardteam.github.io/HostlistsRegistry/assets/filter_1.txt",
            "https://raw.githubusercontent.com/AdguardTeam/HostlistsRegistry/main/assets/filter_1.txt",
        ),
    ),
    XIAOMI(
        "xiaomi", "Xiaomi trackers", 100,
        listOf(
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/native.xiaomi-onlydomains.txt",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.xiaomi-onlydomains.txt",
            "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/native.xiaomi-onlydomains.txt",
        ),
    ),
    THREAT(
        "threat", "Malware & scams (HaGeZi TIF)", 30_000,
        listOf(
            "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/tif.mini-onlydomains.txt",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/tif.mini-onlydomains.txt",
            "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/tif.mini-onlydomains.txt",
        ),
    );

    val asset get() = "lists/$id.list"
}

/*
 * Measured 2026-11-22 on 50 app ad/tracker domains and 3,555 listed ad servers:
 * Standard 49 and 3,322 with nothing broken. Strong 50 and 3,365, breaks Google sponsored links.
 */
enum class Strength(val title: String, val detail: String, val sources: List<ListSource>) {
    STANDARD("Standard", "Blocks nearly everything and rarely breaks apps.", listOf(ListSource.PRO, ListSource.ADGUARD)),
    STRONG("Strong", "Blocks a little more. Google's sponsored links won't open.", listOf(ListSource.PRO_PLUS, ListSource.ADGUARD)),
}

enum class LookupMode(val title: String, val detail: String) {
    ENCRYPTED(
        "Encrypted (recommended)",
        "Allowed lookups are hidden from your internet provider. If that fails or gets limited, your provider's DNS takes over by itself.",
    ),
    ENCRYPTED_ONLY(
        "Strict encrypted",
        "Never falls back to your internet provider's DNS (except for local Wi-Fi login pages). Lookups may fail if encrypted servers are blocked.",
    ),
    NETWORK("My internet provider's DNS", "No other company involved, but your provider sees which sites you look up."),
}

enum class Mode(val title: String, val detail: String) {
    ADBLOCK("Ad block only", "Blocks ads on your phone with zero VPN speed overhead."),
    ADBLOCK_VPN("Ad block + VPN", "Unblocks sites in another country while still blocking ads."),
    VPN_ONLY("VPN only", "Unblocks sites in another country with ad blocking off."),
}

enum class ThemeMode(val title: String, val detail: String) {
    SYSTEM("Follow phone", "Light by day, true OLED black in dark mode."),
    OLED("True OLED dark", "Always pure black (#000000) for OLED screens."),
    LIGHT("Light", "Always light."),
}
