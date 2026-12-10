"""读安卓真机界面的共用底层：控件树读取、深链打开、翻页、结构化落盘。

各平台脚本只负责把控件树翻译成卡片，不各自重复这些动作。
"""
import json, os, re, subprocess, sys, time

DATA = os.environ.get("GROWTH_DATA") or os.path.join(os.getcwd(), "growth", "data")
XML = "/tmp/growth-ui.xml"


def sh(cmd):
    return subprocess.run(cmd, shell=True, capture_output=True, text=True).stdout


def dump():
    from xml.etree import ElementTree as ET
    # uiautomator 常被系统杀掉（rc=137），而且失败时设备上留着上一屏的文件，
    # 拉下来会把旧界面当成这一屏。所以每次换文件名，只认命令自己报「dumped to」的那一次。
    for attempt in range(8):
        remote = f"/sdcard/growth-ui-{attempt}-{int(time.time() * 1000) % 100000}.xml"
        out = sh(f"adb shell uiautomator dump {remote} 2>&1")
        if "dumped to" not in out:
            time.sleep(0.8)
            continue
        if os.path.exists(XML):
            os.remove(XML)
        sh(f"adb pull {remote} {XML} >/dev/null 2>&1")
        sh(f"adb shell rm -f {remote} >/dev/null 2>&1")
        try:
            return ET.parse(XML).getroot()
        except (OSError, ET.ParseError):
            time.sleep(0.8)
    sys.exit("读不到控件树：手机没连上、屏幕锁着，或 uiautomator 被系统打断")


def bounds(n):
    return list(map(int, re.findall(r"\d+", n.get("bounds", "0,0,0,0"))))


def text_of(n):
    return (n.get("text") or n.get("content-desc") or "").strip()


def rid(n):
    return n.get("resource-id", "").split("/")[-1]


def parse_count(s):
    """把「3860」「1.2万」「3千」「2.4K」「1.1M」统一成整数，认不出返回 None。"""
    s = s.strip().replace(",", "")
    m = re.fullmatch(r"(\d+(?:\.\d+)?)\s*(亿|万|千|K|k|M|m|w|B|b)?", s)
    if not m:
        return None
    unit = {"亿": 1e8, "B": 1e8, "b": 1e8, "万": 1e4, "w": 1e4, "千": 1e3, "K": 1e3, "k": 1e3, "M": 1e6, "m": 1e6}.get(m.group(2), 1)
    return int(float(m.group(1)) * unit)


def open_link(pkg, url, user=0):
    sh(f'adb shell am start --user {user} -p {pkg} -a android.intent.action.VIEW -d "{url}"')


def wake():
    sh("adb shell input keyevent KEYCODE_WAKEUP")


def swipe_up(ms=450, pause=1.8):
    sh(f"adb shell input swipe 540 1900 540 650 {ms}")
    time.sleep(pause)


def tap(x, y):
    sh(f"adb shell input tap {x} {y}")


def tap_node(n):
    b = bounds(n)
    tap((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)


def back():
    sh("adb shell input keyevent KEYCODE_BACK")


def wait_until(pred, timeout=25, step=2.0):
    """网络慢时页面先是骨架屏，轮询到出现目标控件再读。"""
    end = time.time() + timeout
    root = dump()
    while time.time() < end:
        if pred(root):
            return root
        time.sleep(step)
        root = dump()
    return root


def append(name, rows):
    os.makedirs(DATA, exist_ok=True)
    with open(os.path.join(DATA, name), "a") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def load(name):
    p = os.path.join(DATA, name)
    if not os.path.exists(p):
        return []
    return [json.loads(l) for l in open(p)]
