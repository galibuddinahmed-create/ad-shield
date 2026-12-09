"""End-to-end test: the signed release APK on an emulator, with a stand-in second VPN app.

Everything goes through what a person would touch (the app's buttons, Android's permission box) and
what other apps would see (their own lookups and connections). The most important promise: Ad Shield
never disconnects the owner's VPN.
"""
import re
import subprocess
import time
from pathlib import Path

APP = "com.gahmed.adshield"
FAKE = "com.fake.vpn"
APK = "out/Ad-Shield.apk"
FAKE_APK = "fakevpn/build/outputs/apk/debug/fakevpn-debug.apk"
ROOT = Path(__file__).resolve().parent.parent
NOWHERE = {"0.0.0.0", "::"}

out = Path("e2e-out")
out.mkdir(exist_ok=True)
results = []
counter = 0


def adb(*args, check=True, binary=False):
    done = subprocess.run(["adb", *args], capture_output=True, timeout=240)
    if check and done.returncode != 0:
        raise RuntimeError(f"adb {args} failed: {done.stdout!r} {done.stderr!r}")
    return done.stdout if binary else done.stdout.decode("utf-8", "replace")


def shell(command, check=True):
    return adb("shell", command, check=check)


def log():
    return adb("logcat", "-d", "-v", "time", "-s", "AdShield:V", "FakeVpn:V", "AndroidRuntime:E", check=False)


def wait_for(condition, seconds, every=1.0):
    end = time.time() + seconds
    while time.time() < end:
        value = condition()
        if value:
            return value
        time.sleep(every)
    return None


def screenshot(name):
    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True, check=False))


def check(name, ok, detail=""):
    results.append((name, bool(ok)))
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {str(detail)[:400]}", flush=True)
    if not ok:
        safe = re.sub(r"[^a-z0-9]+", "-", name.lower())
        text = log()
        (out / f"fail-{safe}.log").write_text(text, encoding="utf-8")
        # Enough in the job log to diagnose without fetching the artifacts.
        for line in text.splitlines()[-22:]:
            print(f"      | {line[:300]}", flush=True)
        screenshot(f"fail-{safe}")


def mark():
    """Returns a function giving the log since now."""
    global counter
    counter += 1
    marker = f"marker-{counter}-"
    shell(f"log -t FakeVpn {marker}")
    return lambda: log().rsplit(marker, 1)[-1]


def state():
    found = re.findall(r"state ([A-Z_0-9]+)\s*$", log(), flags=re.M)
    return found[-1] if found else None


def becomes(wanted, seconds):
    return wait_for(lambda: state() == wanted, seconds)


def fake(command, target="", seconds=30):
    global counter
    counter += 1
    tag = f"t{counter}x"
    extra = f" --es target '{target}'" if target else ""
    shell(f"am start -f 0x18000000 -n {FAKE}/.FakeActivity --es cmd {command} --es tag {tag}{extra}")
    found = wait_for(lambda: re.findall(rf"r={tag} (.*)", log()), seconds, every=0.5)
    return found[0].strip() if found else "no answer"


def lookup(name):
    answer = fake("lookup", name).split()
    if len(answer) != 2:
        return set(), 99_999
    addresses, took = answer
    return set(addresses.split(",")), int(took)


def is_blocked(name):
    addresses, _ = lookup(name)
    return bool(addresses) and addresses <= NOWHERE


def resolves(name):
    addresses, _ = lookup(name)
    return bool(addresses - NOWHERE - {"error"})


def names(file):
    return (ROOT / "app/src/test/resources" / file).read_text().split()


def open_app():
    shell(f"am start -f 0x14000000 -n {APP}/.MainActivity")  # clear top: back to the main screen
    time.sleep(3)


def find_on_screen(text):
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)  # never read a stale screen
    xml = shell("cat /sdcard/ui.xml", check=False)
    for node in re.findall(r"<node [^>]*>", xml):
        label = re.search(r' text="([^"]*)"', node)
        if label and label.group(1).lower() == text.lower():
            x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            if y2 > y1:
                return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def tap(text, scrolls=4):
    for attempt in range(scrolls + 3):
        spot = find_on_screen(text)
        if spot:
            shell(f"input tap {spot[0]} {spot[1]}")
            time.sleep(2)
            return True
        if 2 <= attempt < scrolls + 2:
            shell("input swipe 500 1600 500 700 300")
        time.sleep(1.5)
    xml = shell("cat /sdcard/ui.xml", check=False)
    print(f"      | no '{text}' on screen: {re.findall(r' text=.([^' + chr(34) + ']+)', xml)[:30]}", flush=True)
    return False


def posted(number):
    """Is Ad Shield's notification with this ID up? (1 = the permanent one, 2 = the problem alert.)"""
    dump = shell("dumpsys notification --noredact")
    if "Notification List:" not in dump and "NotificationRecord" not in dump:
        raise RuntimeError("couldn't read the notifications")
    return bool(re.search(rf"NotificationRecord\([^\n]*pkg={re.escape(APP)} [^\n]*\bid={number} ", dump))


def in_foreground():
    dump = shell(f"dumpsys activity services {APP}/.ShieldService", check=False)
    return "isForeground=true" in dump


def shows(text):
    """Anywhere on the screen. Android puts some screen titles in content-desc rather than text."""
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
    return text.lower() in shell("cat /sdcard/ui.xml", check=False).lower()


def flip_switch(to_on):
    """Flips the main switch on Android's own settings screen, the way a person would."""

    def switch():
        shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
        for node in re.findall(r"<node [^>]*>", shell("cat /sdcard/ui.xml", check=False)):
            if 'checkable="true"' in node:
                x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                return (x1 + x2) // 2, (y1 + y2) // 2, 'checked="true"' in node
        return None

    found = wait_for(switch, 15)
    if not found:
        xml = shell("cat /sdcard/ui.xml", check=False)
        print(f"      | no switch on screen: {re.findall(r' text=.([^' + chr(34) + ']+)', xml)[:30]}", flush=True)
        return False
    x, y, on = found
    if on != to_on:
        shell(f"input tap {x} {y}")
        time.sleep(2)
    after = switch()
    return bool(after) and after[2] == to_on


def wait_booted():
    adb("wait-for-device")
    booted = wait_for(lambda: shell("getprop sys.boot_completed", check=False).strip() == "1", 300, every=2)
    if not booted:
        raise RuntimeError("the emulator didn't finish booting")
    time.sleep(10)
    shell("wm dismiss-keyguard", check=False)


def become_root():
    adb("root", check=False)
    time.sleep(3)
    adb("wait-for-device")


def wait_online():
    return wait_for(lambda: resolves("www.google.com"), 90, every=3)


def setup():
    wait_booted()
    for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        shell(f"settings put global {setting} 0")
    shell("settings put global hide_error_dialogs 1")
    shell("settings put global private_dns_mode off")
    shell("svc power stayon true")
    become_root()
    adb("logcat", "-G", "8M", check=False)
    adb("install", "-r", FAKE_APK)
    adb("install", "-r", APK)
    sdk = int(shell("getprop ro.build.version.sdk").strip())
    if sdk >= 33:
        shell(f"pm grant {APP} android.permission.POST_NOTIFICATIONS")
    shell(f"appops set {FAKE} ACTIVATE_VPN allow")


def turning_on():
    check("internet works before the test", wait_online())
    check("an ad server resolves without the blocker", resolves("googleads.g.doubleclick.net"))
    before = fake("info")

    open_app()
    screenshot("01-off")
    check("Turn on button", tap("Turn on"))
    screenshot("02-permission-box")
    check("Android's permission box accepted", tap("OK"))
    check("starts blocking", becomes("BLOCKING", 30))
    time.sleep(3)
    screenshot("03-blocking")
    return before


def blocking(before):
    ads = names("ads.txt")[:22]
    missed = [name for name in ads if not is_blocked(name)]
    check("ad servers are blocked in other apps", len(missed) <= 2, f"missed {missed}")

    good = names("must-work.txt")[:26]
    broken = [name for name in good if not resolves(name)]
    check("normal apps' servers resolve", len(broken) <= 1, f"broken {broken}")

    check("HTTPS works", fake("http", "https://www.google.com/generate_204") == "204")
    check("the MT5 alarm's relay works", fake("http", "https://ntfy.sh/v1/health") == "200")
    check("Firefox's canary gets no address", not resolves("use-application-dns.net"))

    info = fake("info")
    check("apps see a working connection", "validated=true" in info, info)
    metered = [re.search(r"metered=(\w+)", text) for text in (before, info)]
    check("metering is unchanged", all(metered) and metered[0].group(1) == metered[1].group(1), f"{before} / {info}")
    check("neither IPv4 nor IPv6 is cut off", "unreachable" not in info and "throw" not in info, info)

    burst = fake("burst", ",".join(good), seconds=120)
    failed = re.search(r"failed=(\d+)", burst)
    check("300 lookups at once", failed and int(failed.group(1)) <= 15, burst)


def private_dns():
    shell("settings put global private_dns_specifier dns.google")
    shell("settings put global private_dns_mode hostname")
    check("warns when Private DNS has an address", becomes("PRIVATE_DNS", 30))
    check("no extra alert while the notification shows", not posted(2))
    open_app()
    screenshot("04-private-dns")
    shell("settings put global private_dns_mode off")
    check("warning clears when it's off", becomes("BLOCKING", 30))

    shell("settings put global private_dns_mode opportunistic")
    time.sleep(4)
    addresses, took = lookup("ib.adnxs.com")
    check("Private DNS Automatic still blocks", addresses and addresses <= NOWHERE, addresses)
    check("and is not slow", took < 1500, took)
    shell("settings put global private_dns_mode off")
    time.sleep(3)


def fallback():
    servers = ("8.8.8.8", "8.8.4.4", "94.140.14.140", "9.9.9.9")
    for ip in servers:
        shell(f"iptables -I OUTPUT -d {ip} -p tcp --dport 443 -j REJECT")
        shell(f"iptables -I OUTPUT -d {ip} -p tcp --dport 853 -j REJECT")
    working = [name for name in ("www.wikipedia.org", "www.python.org", "www.debian.org") if resolves(name)]
    check("lookups survive every encrypted server failing", len(working) >= 2, working)
    check("and ads stay blocked", is_blocked("ads.pubmatic.com"))
    for ip in servers:
        shell(f"iptables -D OUTPUT -d {ip} -p tcp --dport 443 -j REJECT")
        shell(f"iptables -D OUTPUT -d {ip} -p tcp --dport 853 -j REJECT")


def encrypted_route():
    # With plain DNS refused for Ad Shield alone, only the encrypted route is left. Without this test,
    # broken encryption would hide behind the fallback and quietly show lookups to the ISP.
    uid = shell(f"stat -c %u /data/data/{APP}").strip()
    rule = f"OUTPUT -m owner --uid-owner {uid} -p udp --dport 53 -j REJECT"
    shell(f"iptables -I {rule}")
    working = [name for name in ("www.kernel.org", "www.mozilla.org", "www.apache.org") if resolves(name)]
    check("the encrypted route works by itself", len(working) >= 2, working)
    shell(f"iptables -D {rule}")


def list_update():
    file = f"/data/data/{APP}/files/lists/pro.rules"
    before = shell(f"stat -c %Y {file}").strip()
    open_app()
    tap("Settings")
    check("Update now button", tap("Update now"))
    check("lists update over the internet", wait_for(lambda: shell(f"stat -c %Y {file}").strip() != before, 120, every=3))
    screenshot("05-lists-updated")
    check("still blocking after an update", is_blocked("bidder.criteo.com"))
    shell("input keyevent KEYCODE_BACK")


def names_not_saved():
    saved = shell(f"grep -r -l -a -e rubiconproject -e wikipedia.org /data/data/{APP}/shared_prefs /data/data/{APP}/files", check=False).strip()
    check("looked-up names are never saved", not saved, saved)
    own = [line for line in log().splitlines() if "AdShield" in line and ("rubiconproject" in line or "wikipedia.org" in line)]
    check("looked-up names are never logged", not own, own[:2])


def allow_rule():
    name = "static.criteo.net"
    check("rule test name starts blocked", is_blocked(name))
    open_app()
    tap("What was blocked")
    screenshot("05-what-was-blocked")
    chosen = tap(name) and tap("Always allow")
    check("Always allow can be tapped", chosen)
    time.sleep(13)  # blocked answers are kept for 10 seconds
    check("an allowed name then resolves", resolves(name))
    shell("input keyevent KEYCODE_BACK")


def other_vpn():
    since = mark()
    check("another VPN can connect", fake("connect") == "prepared")
    check("its tunnel comes up", wait_for(lambda: "established" in since(), 20))
    check("blocker steps aside", becomes("OTHER_VPN", 25))
    check("no blocking during the VPN", resolves("securepubads.g.doubleclick.net"))
    open_app()
    screenshot("06-paused-for-vpn")
    shell(f"am start-foreground-service -n {APP}/.ShieldService -a {APP}.RESUME")  # as root: "Resume now"
    time.sleep(50)
    text = since()
    check("never disconnects the VPN", "REVOKED" not in text and "tunnel up" not in text and state() == "OTHER_VPN")

    since = mark()
    fake("disconnect")
    time.sleep(10)
    check("doesn't grab the slot at once", "tunnel up" not in since())
    check("resumes by itself after the VPN", becomes("BLOCKING", 60))
    check("blocks again", is_blocked("fastlane.rubiconproject.com"))


def reconnect_gap():
    since = mark()
    fake("connect")
    becomes("OTHER_VPN", 25)
    fake("disconnect")
    time.sleep(14)
    fake("connect")
    time.sleep(35)
    text = since()
    check("a VPN changing server keeps the slot", "REVOKED" not in text and "tunnel up" not in text)
    fake("disconnect")
    check("resumes after that", becomes("BLOCKING", 70))


def split_tunnel():
    since = mark()
    fake("split")
    check("sees a VPN that leaves Ad Shield out", becomes("OTHER_VPN", 25))
    time.sleep(50)
    text = since()
    check("and doesn't disconnect it", "REVOKED" not in text and "tunnel up" not in text)
    fake("disconnect")
    check("resumes after a split VPN", becomes("BLOCKING", 70))


def slow_vpn():
    since = mark()
    fake("slow")
    connected = wait_for(lambda: "established" in since() or "establish-failed" in since(), 70)
    text = since()
    check("a slow-connecting VPN isn't cut off", connected and "establish-failed" not in text and "tunnel up" not in text)
    time.sleep(8)
    fake("disconnect")
    check("resumes after the slow VPN", becomes("BLOCKING", 70))


def cancelled_at_once():
    since = mark()
    fake("connect")
    fake("disconnect")  # within a second, like tapping Cancel straight away
    resumed = wait_for(lambda: "tunnel up" in since(), 215, every=3)
    if not resumed:
        dump = shell("dumpsys connectivity", check=False)
        for line in dump.splitlines():
            if "VPN" in line or "tun" in line:
                print("      > " + line[:420], flush=True)
        print("      > " + shell("ip -o link", check=False)[:1500], flush=True)
    check("resumes after a VPN is cancelled straight away", resumed)


def hide_notification():
    check("the notification shows to begin with", wait_for(lambda: posted(1), 15))
    open_app()
    tap("Settings")
    screenshot("10-notification-showing")
    opened = tap("Hide notification")
    check("Hide opens Android's switch for that notification", opened and wait_for(lambda: shows("Blocking status"), 15))
    screenshot("11-android-switch")
    check("the switch can be turned off", opened and flip_switch(to_on=False))
    screenshot("12-android-switch-off")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(3)
    check("Settings then says Hidden", find_on_screen("Hidden"))
    screenshot("13-notification-hidden")
    check("the notification is gone", wait_for(lambda: not posted(1), 15))
    check("the service keeps running while hidden", in_foreground())
    check("still blocking while hidden", is_blocked("bidder.criteo.com"))


def hidden_alert():
    shell("settings put global private_dns_specifier dns.google")
    shell("settings put global private_dns_mode hostname")
    check("while hidden, notices Private DNS", becomes("PRIVATE_DNS", 30))
    check("and posts an alert", wait_for(lambda: posted(2), 15))
    check("without bringing the notification back", not posted(1))
    shell("cmd statusbar expand-notifications", check=False)
    time.sleep(3)
    screenshot("14-problem-alert")
    shell("cmd statusbar collapse", check=False)
    shell("settings put global private_dns_mode off")
    check("while hidden, recovers from it", becomes("BLOCKING", 30))
    check("the alert clears", wait_for(lambda: not posted(2), 15))


def hidden_vpn():
    since = mark()
    check("while hidden, another VPN can connect", fake("connect") == "prepared")
    check("while hidden, steps aside", becomes("OTHER_VPN", 25))
    time.sleep(45)
    text = since()
    check("while hidden, never disconnects the VPN", "REVOKED" not in text and "tunnel up" not in text)
    check("stays hidden during the VPN", not posted(1))

    since = mark()
    started = time.time()
    fake("disconnect")
    resumed = wait_for(lambda: "tunnel up" in since(), 90)
    took = round(time.time() - started)
    check("while hidden, resumes within 50 seconds", resumed and took <= 50, f"{took} seconds")
    check("while hidden, blocks again", is_blocked("fastlane.rubiconproject.com"))
    check("stays hidden after the VPN", not posted(1))


def still_hidden(after):
    time.sleep(3)
    check(f"stays hidden after {after}", not posted(1) and in_foreground())


def show_notification():
    open_app()
    tap("Settings")
    opened = tap("Show notification")
    check("Show opens the same switch", opened and wait_for(lambda: shows("Blocking status"), 15))
    check("the switch can be turned back on", opened and flip_switch(to_on=True))
    shell("input keyevent KEYCODE_BACK")
    time.sleep(3)
    check("Settings then says Showing", find_on_screen("Showing"))
    check("the notification comes back", wait_for(lambda: posted(1), 15))


def killed():
    fake("connect")
    becomes("OTHER_VPN", 25)
    since = mark()
    shell(f"kill -9 $(pidof {APP})", check=False)
    restarted = wait_for(lambda: "start restart" in since(), 90)
    check("restarts after being killed", restarted)
    time.sleep(10)
    check("restart doesn't disconnect the VPN", "REVOKED" not in since() and "tunnel up" not in since())
    fake("disconnect")
    check("resumes after kill and VPN", becomes("BLOCKING", 70))

    since = mark()
    time.sleep(5)
    pid = shell(f"pidof {APP}", check=False).strip()
    shell(f"kill -9 {pid}", check=False)
    recovered = wait_for(lambda: "tunnel up" in since(), 120)
    if not recovered:
        print("      | killed pid", pid, "now", shell(f"pidof {APP}", check=False).strip(), flush=True)
        for line in adb("logcat", "-d", "-v", "time", "-s", "ActivityManager:V", "Vpn:V", check=False).splitlines():
            if APP in line or "estart" in line or "Vpn" in line:
                print("      > " + line[:300], flush=True)
    check("blocks again after being killed", recovered)
    still_hidden("being killed")


def abandoned():
    since = mark()
    fake("claim")
    check("waits when a VPN only starts connecting", becomes("WAITING", 20))
    time.sleep(90)
    check("still waiting after 90 seconds", "tunnel up" not in since())
    check("gives up waiting after 3 minutes", becomes("BLOCKING", 130))


def pause_button():
    open_app()
    check("Pause button", tap("Pause 5 minutes"))
    check("pauses", becomes("PAUSED", 15))
    check("ads load while paused", resolves("c.amazon-adsystem.com"))
    check("Resume button", tap("Resume now"))
    check("resume works", becomes("BLOCKING", 15))


def dozing():
    shell("dumpsys battery unplug")
    shell("dumpsys deviceidle force-idle", check=False)
    time.sleep(20)
    shell("dumpsys deviceidle unforce", check=False)
    shell("dumpsys battery reset")
    check("works after deep sleep", is_blocked("cdn.taboola.com") and resolves("github.com"))


def network_change():
    shell("svc wifi disable")
    time.sleep(8)
    shell("svc wifi enable")
    check("internet returns after a network change", wait_online())
    check("still blocking after it", is_blocked("widgets.outbrain.com"))


def update_and_reboot():
    since = mark()
    adb("install", "-r", APK)
    check("carries on after an app update", wait_for(lambda: "tunnel up" in since(), 90))
    still_hidden("an app update")

    adb("reboot")
    time.sleep(15)
    wait_booted()
    become_root()
    check("carries on after a phone restart", wait_for(lambda: "tunnel up" in log(), 240, every=3))
    check("internet works after restart", wait_online())
    check("blocks after restart", is_blocked("mc.yandex.ru"))
    still_hidden("a phone restart")


def screens_and_off():
    open_app()
    screenshot("07-main")
    tap("Settings")
    screenshot("08-settings")
    shell("input keyevent KEYCODE_BACK")
    shell("cmd uimode night yes", check=False)
    time.sleep(3)
    open_app()
    screenshot("09-dark")
    check("Turn off button", tap("Turn off"))
    check("switches off", becomes("OFF", 15))
    time.sleep(3)
    check("no notifications are left when off", not posted(1) and not posted(2))
    check("nothing is blocked when off", resolves("tpc.googlesyndication.com"))


def main():
    setup()
    before = turning_on()
    blocking(before)
    for step in (
        private_dns, fallback, encrypted_route, list_update, allow_rule, other_vpn, reconnect_gap, split_tunnel, slow_vpn,
        cancelled_at_once,
        # From here to show_notification, everything runs with the notification hidden.
        hide_notification, hidden_alert, hidden_vpn,
        killed, abandoned, pause_button, dozing, network_change, names_not_saved, update_and_reboot,
        show_notification, screens_and_off,
    ):
        print(f"--- {step.__name__}", flush=True)
        try:
            step()
        except Exception as error:
            check(f"{step.__name__} ran to the end", False, repr(error))

    crashes = [line for line in log().splitlines() if "AndroidRuntime" in line and APP in line]
    check("no crashes", not crashes, crashes[:3])
    (out / "full.log").write_text(log(), encoding="utf-8")
    failed = [name for name, ok in results if not ok]
    summary = f"{len(results) - len(failed)}/{len(results)} passed"
    (out / "results.txt").write_text(
        "\n".join(f"{'PASS' if ok else 'FAIL'}  {name}" for name, ok in results) + f"\n\n{summary}\n", encoding="utf-8"
    )
    print(summary, flush=True)
    raise SystemExit(1 if failed else 0)


if __name__ == "__main__":
    main()
