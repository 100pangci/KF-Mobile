"""Build both isolated targets, measure on one selected device, and verify an in-place upgrade."""

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
from contextlib import ExitStack
from datetime import datetime
from pathlib import Path

from summarize import summarize

ROOT = Path(__file__).resolve().parents[1]
TARGET = "app.kf.mobile.bench"
TEST = "app.kf.benchmark"
RUNNER = f"{TEST}/androidx.test.runner.AndroidJUnitRunner"


def command(*args, timeout=120):
    result = subprocess.run(args, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=timeout)
    if result.returncode:
        raise RuntimeError((result.stdout + result.stderr)[-2000:])
    return result.stdout.strip()


def check_memory(samples):
    phases = ["home", *(f"{step}{i}" for i in range(10) for step in ("scroll", "back")), "idle5s", "idle30s"]
    if len(samples) != len(phases):
        raise ValueError("Incomplete memory samples")
    values = []
    for phase, line in zip(phases, samples):
        pages = int(phase.startswith("scroll"))
        match = re.fullmatch(rf"{phase} pssKiB=([1-9]\d*) pages={pages} requests=0", line)
        if not match:
            raise ValueError(f"Invalid memory sample for {phase}")
        values.append(int(match.group(1)))
    return values


def versions_for(reader_upgrade=False, ui_upgrade=False, release_upgrade=False, v12=False):
    if v12:
        return {5: "baseline5", 6: "v6"}
    if release_upgrade:
        return {4: "baseline4", 5: "v5"}
    if ui_upgrade:
        return {3: "baseline3", 4: "v4"}
    return {2: "baseline2", 3: "v3"} if reader_upgrade else {1: "v1", 2: "v2"}


def build(folder, offline, reader_upgrade=False, ui_upgrade=False, release_upgrade=False, v12=False):
    wrapper = [ROOT / "gradlew.bat"] if os.name == "nt" else ["sh", "gradlew"]
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "37.0.0"
    aapt = tools / ("aapt2.exe" if os.name == "nt" else "aapt2")
    signer = tools / ("apksigner.bat" if os.name == "nt" else "apksigner")
    certificates = set()
    versions = versions_for(reader_upgrade, ui_upgrade, release_upgrade, v12)
    for version, source in versions.items():
        print(f"Building v{version}", flush=True)
        args = [*wrapper, "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process", "--console=plain", "--quiet",
                f"-PkfBenchmark={source}", ":benchApp:assembleBenchmark"]
        if offline:
            args.append("--offline")
        if version == max(versions):
            args.append(":benchmark:assembleBenchmark")
        subprocess.run(args, cwd=ROOT, check=True)
        apk = folder / f"v{version}.apk"
        shutil.copyfile(ROOT / "benchApp/build/outputs/apk/benchmark/benchApp-benchmark.apk", apk)
        info = command(aapt, "dump", "badging", apk)
        manifest = command(aapt, "dump", "xmltree", "--file", "AndroidManifest.xml", apk)
        if (f"package: name='{TARGET}' versionCode='{version}'" not in info or "application-debuggable" in info
                or "android.permission.INTERNET" in manifest or not re.search(r"profileable.*?android:shell\(\w+\)=true", manifest, re.S)):
            raise RuntimeError(f"Unexpected benchmark manifest for {apk.name}")
        signature = command(signer, "verify", "--print-certs", apk)
        certificates.add(re.search(r"certificate SHA-256 digest: (\w+)", signature).group(1))
    if len(certificates) != 1:
        raise RuntimeError("The target signing certificates differ")
    test = folder / "test.apk"
    shutil.copyfile(ROOT / "benchmark/build/outputs/apk/benchmark/benchmark-benchmark.apk", test)
    if f"package: name='{TEST}'" not in command(aapt, "dump", "badging", test):
        raise RuntimeError("Unexpected instrumentation APK")


class Device:
    def __init__(self, serial, folder, heaps=False):
        self.serial = serial
        self.folder = folder
        self.heaps = heaps
        self.emulator = self.shell("getprop", "ro.kernel.qemu") == "1"

    def adb(self, *args, timeout=120):
        return command("adb", "-s", self.serial, *args, timeout=timeout)

    def shell(self, *args):
        return self.adb("shell", *args)

    def environment(self):
        def field(text, pattern):
            match = re.search(pattern, text)
            return match.group(1) if match else None

        return {
            "emulator": self.emulator,
            "model": self.shell("getprop", "ro.product.model"),
            "sdk": self.shell("getprop", "ro.build.version.sdk"),
            "size": self.shell("wm", "size"),
            "density": self.shell("wm", "density"),
            "refreshHz": field(self.shell("dumpsys", "display"), r"renderFrameRate[ =]([\d.]+)"),
            "batteryTenthsC": field(self.shell("dumpsys", "battery"), r"temperature:\s*(-?\d+)"),
            "thermalStatus": field(self.shell("dumpsys", "thermalservice"), r"Thermal Status:\s*(\d+)"),
        }

    def instrument(self, label, case):
        print(f"Running {label}", flush=True)
        remote = f"/sdcard/Android/media/{TEST}/{self.folder.name}-{label}"
        args = ["shell", "am", "instrument", "-w", "-e", "class", f"{TEST}.{case}", "-e", "additionalTestOutputDir", remote]
        if self.emulator:
            args.extend(["-e", "androidx.benchmark.suppressErrors", "EMULATOR"])
        output = self.adb(*args, RUNNER, timeout=1200)
        (self.folder / f"{label}.txt").write_text(output, encoding="utf-8")
        expected = "4 tests" if case == "ReaderBenchmark" else "1 test"
        if f"OK ({expected})" not in output:
            raise RuntimeError(output[-2000:])
        if case == "ReaderBenchmark":
            self.adb("pull", remote, self.folder / label)
        return re.findall(r"INSTRUMENTATION_STATUS: kfSample=([^\r\n]+)", output)

    def measure(self, version):
        before = self.environment()
        self.instrument(version, "ReaderBenchmark")
        after = self.environment()
        timing = summarize(self.folder / version / f"{TEST}-benchmarkData.json", minimum=10, check_traces=True)
        traces = sum(t["iterations"] for t in timing.values())
        samples = self.instrument(version + "Memory", "FixtureChecks#memorySamples")
        values = check_memory(samples)
        result = {"before": before, "after": after, "timing": timing, "samples": samples,
                  "peakSampleKiB": max(values), "idleKiB": values[-1], "traces": traces,
                  "sha256": hashlib.sha256((self.folder / f"{version}.apk").read_bytes()).hexdigest()}
        (self.folder / f"{version}.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(json.dumps(timing), f"PSS peak/idle {max(values)}/{values[-1]} KiB", flush=True)
        if self.heaps:
            # Collect only after the final idle PSS sample, in the isolated fixture process.
            remote = f"/data/local/tmp/kf-{self.folder.name}-{version}.hprof"
            try:
                self.shell("am", "dumpheap", "-g", TARGET, remote)
                self.adb("pull", remote, self.folder / f"{version}.hprof")
            finally:
                self.shell("rm", "-f", remote)

    def run(self, reader_upgrade=False, ui_upgrade=False, release_upgrade=False, v12=False, *, new_first=False):
        old, new = (f"v{i}" for i in versions_for(reader_upgrade, ui_upgrade, release_upgrade, v12))
        installed = self.shell("pm", "list", "packages", "app.kf").splitlines()
        if any(f"package:{pkg}" in installed for pkg in (TARGET, TEST)):
            raise RuntimeError(f"Remove the previous isolated test packages {TARGET} and {TEST} before measuring")
        rotation = self.shell("wm", "user-rotation").split()
        old_rotation = self.shell("settings", "get", "system", "user_rotation")
        # Register cleanup only after each successful install. Even if one cleanup fails,
        # ExitStack still attempts the remaining callbacks, including orientation recovery.
        with ExitStack() as cleanup:
            cleanup.callback(self.shell, "wm", "user-rotation", *rotation)
            if rotation == ["free"] and old_rotation in ("0", "1", "2", "3"):
                cleanup.callback(self.shell, "wm", "user-rotation", "lock", old_rotation)
            self.adb("install", "-t", self.folder / "test.apk")
            cleanup.callback(self.adb, "uninstall", TEST)
            if new_first:
                # Drop the whole temporary installation before starting the normal upgrade path.
                self.adb("install", "-t", self.folder / f"{new}.apk")
                try:
                    self.measure(new)
                finally:
                    self.adb("uninstall", TARGET)
            self.adb("install", "-t", self.folder / f"{old}.apk")
            cleanup.callback(self.adb, "uninstall", TARGET)
            self.measure(old)
            self.instrument("bookmark", "FixtureChecks#createLegacyBookmark")
            self.adb("install", "-t", "-r", self.folder / f"{new}.apk")
            self.instrument("migration", "FixtureChecks#verifyMigration" if old == "v1" else "FixtureChecks#verifyReaderUpgrade")
            if self.shell("pm", "clear", TARGET) != "Success":
                raise RuntimeError("Could not reset the isolated fixture")
            if not new_first:
                self.measure(new)
            print(self.instrument("navigation", "FixtureChecks#thirtyTopicsWithRefreshRotationAndSlowResponses"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Dedicated, unlocked Android test device")
    parser.add_argument("--offline", action="store_true", help="Use only Gradle's local dependencies")
    upgrade = parser.add_mutually_exclusive_group()
    upgrade.add_argument("--reader-upgrade", action="store_true", help="Compare pinned v0.2 with the workspace")
    upgrade.add_argument("--ui-upgrade", action="store_true", help="Compare pinned v0.3 with the workspace")
    upgrade.add_argument("--release-upgrade", action="store_true", help="Compare pinned v1.0.0 sources with the workspace")
    upgrade.add_argument("--v12", action="store_true", help="Compare pinned v1.1.0 sources with the workspace")
    parser.add_argument("--new-first", action="store_true", help="Measure the workspace first, then run the old-to-new upgrade check")
    parser.add_argument("--heaps", action="store_true", help="Capture post-GC heaps on supported test systems")
    options = parser.parse_args()
    folder = ROOT / ".local" / "benchmarks" / datetime.now().strftime("%Y%m%d-%H%M%S")
    folder.mkdir(parents=True)
    print(folder, flush=True)
    device = Device(options.serial, folder, options.heaps)
    build(folder, options.offline, options.reader_upgrade, options.ui_upgrade, options.release_upgrade, options.v12)
    device.run(options.reader_upgrade, options.ui_upgrade, options.release_upgrade, options.v12, new_first=options.new_first)
