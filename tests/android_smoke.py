"""Run against a freshly installed Pocket on a disposable Android emulator."""

import re
import subprocess
import time
import xml.etree.ElementTree as ET


def shell(*args):
    return subprocess.check_output(
        ["adb", "shell", *map(str, args)], timeout=120, text=True
    ).strip()


def wait_for(label, landscape=False):
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            result = shell(
                "rm -f /sdcard/pocket.xml && uiautomator dump /sdcard/pocket.xml"
                " >/dev/null && cat /sdcard/pocket.xml"
            )
        except subprocess.CalledProcessError:
            time.sleep(1)
            continue
        if "<hierarchy" not in result:
            continue
        root = ET.fromstring(result)
        rotated = root.get("rotation") in {"1", "3"}
        if rotated == landscape and label in result:
            return list(root.iter("node"))
    raise RuntimeError(f"Missing {label!r} in landscape={landscape}")


def main():
    if shell("getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Use a disposable Android emulator")
    original = {
        name: shell("settings", "get", "system", name)
        for name in ("accelerometer_rotation", "user_rotation")
    }
    try:
        shell("settings put system accelerometer_rotation 0")
        shell("settings put system user_rotation 0")
        shell("am start -n io.mirofish.pocket/.Pocket")
        nodes = wait_for("https://")
        field = next(n for n in nodes if n.get("class") == "android.widget.EditText")
        x, y, right, bottom = map(int, re.findall(r"\d+", field.get("bounds")))
        shell("input", "tap", (x + right) // 2, (y + bottom) // 2)
        time.sleep(1)
        shell("input text https://example.test/v1")
        wait_for("example.test")
        shell("input keyevent 111")
        for rotation in (1, 0):
            shell("settings", "put", "system", "user_rotation", rotation)
            wait_for("example.test", bool(rotation))
        print("Pocket rendered and kept the entered address through rotation")
    finally:
        for name, value in original.items():
            if value == "null":
                shell("settings", "delete", "system", name)
            else:
                shell("settings", "put", "system", name, value)


if __name__ == "__main__":
    main()
