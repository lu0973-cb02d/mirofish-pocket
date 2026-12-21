"""Install the debug APKs and run the instrumentation test on a disposable AVD."""

import subprocess
from pathlib import Path


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=180, text=True).strip()


def main():
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Use a disposable Android emulator")
    for folder in ("debug", "androidTest/debug"):
        apk, = (Path("build/outputs/apk") / folder).glob("*.apk")
        print(adb("install", "-r", str(apk)))
    result = adb(
        "shell", "am", "instrument", "-w",
        "io.mirofish.pocket.test/io.mirofish.pocket.PocketSmoke",
    )
    print(result)
    if "Pocket smoke passed" not in result:
        raise RuntimeError("Pocket did not complete the Android checks")


if __name__ == "__main__":
    main()
