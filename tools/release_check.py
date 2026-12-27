"""Validate the actual Release APK. The smoke test uses only disposable credentials on an empty AVD."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import secrets
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / 'androidApp/build/outputs'
APK = OUTPUT / 'apk/release/androidApp-release-unsigned.apk'
PACKAGE = 'app.kf.mobile'
MAPPING = OUTPUT / 'mapping/release'
TOOLS = Path(os.environ['ANDROID_HOME']) / 'build-tools/37.0.0'
SIGNER = TOOLS / ('apksigner.bat' if os.name == 'nt' else 'apksigner')


def run(*args, **kwargs):
    return subprocess.check_output(args, cwd=ROOT, stderr=subprocess.STDOUT, timeout=120, **kwargs).decode('utf8', 'replace').strip()


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate(apk):
    run(TOOLS / 'zipalign', '-c', '-P', '16', '4', apk)
    info = run(TOOLS / 'aapt2', 'dump', 'badging', apk)
    count = ((ROOT / 'version-code.txt').read_text().strip() if not (ROOT / '.git').exists()
             else run('git', 'rev-list', '--count', 'HEAD'))
    if (int(count) <= 168 or f"package: name='{PACKAGE}' versionCode='{count}' versionName='1.2.1'" not in info
            or 'application-debuggable' in info or "minSdkVersion:'26'" not in info):
        raise ValueError('Invalid Release metadata')
    with zipfile.ZipFile(apk) as z:
        for abi in ['arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64']:
            library = z.read(f'lib/{abi}/libsqliteJni.so')
            if not library.startswith(b'\x7fELF'):
                raise ValueError('Missing SQLite library')
            # For the bundled SQLite build this section name remains when AGP skips llvm-strip.
            if b'\0.symtab\0' in library:
                raise ValueError(f'Unstripped SQLite library for {abi}. Install the NDK matching the Android Gradle plugin.')
        if any(name.endswith(('.jks', '.keystore', '.env', 'mapping.txt', 'configuration.txt')) for name in z.namelist()):
            raise ValueError('Unexpected APK input')
    return int(count)


def archive(args):
    count = validate(APK)
    revision = args.revision or run('git', 'rev-parse', 'HEAD')
    if not re.fullmatch('[a-f0-9]{40}', revision):
        raise ValueError('Invalid revision')
    files = sorted(p for p in MAPPING.iterdir() if p.is_file())
    for name in ['mapping.txt', 'resources.txt', 'usage.txt', 'seeds.txt', 'configuration.txt']:
        if (MAPPING / name).stat().st_size == 0:
            raise ValueError('Empty R8 diagnostics')
    mapping = (MAPPING / 'mapping.txt').read_text(encoding='utf-8')
    if 'coil3.gif.AnimatedImageDecoder' not in mapping or 'coil3.gif.GifDecoder' not in mapping:
        raise ValueError('Missing GIF decoder mapping')
    # Make a synthetic frame from this exact APK. No crash logs or personal paths are inputs.
    frame = None
    for line in mapping.splitlines():
        if not line.startswith((' ', '#')):
            frame = re.fullmatch(r'(app\.kf\.[\w.]+) -> ([\w.$]+):', line)
        elif frame:
            method = re.fullmatch(r'    (\d+):\d+:\S+ (\w+)\(.*\):\d+(?::\d+)? -> (\w+)', line)
            if method and frame[1] != frame[2] and method[2] != method[3]:
                break
    else:
        raise ValueError('No minified app frame for the Retrace check')
    sample = f'    at {frame[2]}.{method[3]}(SourceFile:{method[1]})\n'
    retrace = Path(os.environ['ANDROID_HOME']) / 'cmdline-tools/latest/bin' / ('retrace.bat' if os.name == 'nt' else 'retrace')
    with tempfile.TemporaryDirectory() as folder:
        raw = Path(folder) / 'frame.txt'
        raw.write_text(sample, encoding='utf8')
        decoded = run(retrace, MAPPING / 'mapping.txt', raw, '--quiet')
        if f'{frame[1]}.{method[2]}(' not in decoded:
            raise ValueError('Retrace did not recover the original method')
    digest = sha(APK)
    meta = {'revision': revision, 'versionCode': count, 'apkSha256': digest, 'bytes': APK.stat().st_size,
            'retrace': {'input': sample.strip(), 'output': decoded},
            'files': {p.name: sha(p) for p in files}}
    args.out.mkdir(parents=True, exist_ok=True)
    name = f'r8-{revision[:12]}-{digest[:16]}'
    manifest = args.out / (name + '.json')
    manifest.write_text(json.dumps(meta, indent=2) + '\n', encoding='utf8')
    with zipfile.ZipFile(args.out / (name + '.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        for p in files + [manifest]:
            z.write(p, p.name)
    print(revision, count, digest, APK.stat().st_size)


def system_anr(display):
    focus = [line.strip() for line in display.splitlines() if line.strip().startswith('mCurrentFocus=')]
    if len(focus) != 1:
        return False
    match = re.fullmatch(r'mCurrentFocus=Window\{[\da-fA-F]+ u0 Application Not Responding: ([\w.:]+)\}', focus[0])
    return bool(match and match[1] in {'android', 'system', 'com.android.systemui', 'com.android.launcher3',
                                      'com.android.phone', 'com.android.inputmethod.latin',
                                      'com.android.permissioncontroller', 'com.android.settings'})


def smoke(args):
    count = validate(APK)
    if not re.fullmatch('emulator-[0-9]+', args.serial):
        raise ValueError('Use a disposable emulator')

    def adb(*cmd):
        return run('adb', '-s', args.serial, *cmd)

    def click(node):
        x, y, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
        adb('shell', 'input', 'tap', str((x + right) // 2), str((y + bottom) // 2))

    def find(label, tap=False):
        # A cold, freshly provisioned AVD may return several empty hierarchies in quick succession.
        deadline = time.monotonic() + 45
        foreground = 'empty'
        waited = False
        while time.monotonic() < deadline:
            xml = adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
            if '</hierarchy>' not in xml:
                time.sleep(1)
                continue
            root = ET.fromstring(xml.split('</hierarchy>', 1)[0] + '</hierarchy>')
            top = root.find('node')
            package = top.get('package') if top is not None else None
            foreground = package if package in {PACKAGE, 'android', 'com.android.systemui', 'com.android.launcher3'} else 'other'
            # Same restriction as CiFocus.kt. An Android-owned dialog can also be an app ANR.
            if args.seed and package == 'android':
                buttons = root.findall(".//node[@resource-id='android:id/aerr_wait'][@enabled='true']")
                if len(buttons) == 1 and not waited:
                    if not system_anr(adb('shell', 'dumpsys', 'window', 'displays')):
                        raise ValueError('Blocking application or unrecognized ANR')
                    print('Waiting for an unresponsive system process on the disposable AVD', flush=True)
                    click(buttons[0])
                    waited = True
                    continue
            for node in root.iter('node'):
                if node.get('package') == PACKAGE and (label == node.get('content-desc') or label in node.get('text', '')):
                    if tap:
                        click(node)
                    return
            time.sleep(0.5)
        raise ValueError(f'Offline fixture did not show {label} (foreground={foreground}, systemWait={waited})')

    if adb('shell', 'getprop', 'ro.kernel.qemu') != '1' or 'package:' + PACKAGE in adb('shell', 'pm', 'list', 'packages').splitlines():
        raise ValueError('Requires an emulator without KF Mobile installed')
    if args.seed:
        manifest = run(TOOLS / 'aapt2', 'dump', 'badging', args.seed.resolve())
        if not args.previous or "package: name='app.kf.mobile' versionCode='4'" not in manifest or 'android.permission.INTERNET' in manifest:
            raise ValueError('Expected the offline upgrade fixture and previous Release')
        if adb('shell', 'settings', 'get', 'global', 'airplane_mode_on') != '1' or adb('shell', 'settings', 'get', 'global', 'wifi_on') != '0':
            raise ValueError('The upgrade emulator must remain offline with Wi-Fi off')
    if args.previous:
        previous = run(TOOLS / 'aapt2', 'dump', 'badging', args.previous.resolve())
        if "package: name='app.kf.mobile' versionCode='134' versionName='1.1.0'" not in previous:
            raise ValueError('Expected v1.1.0 as the upgrade source')
    args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as folder:
        key = Path(folder) / 'temporary.jks'
        env = dict(os.environ, KF_TEMP_PASS=secrets.token_hex(20))
        run('keytool', '-genkeypair', '-keystore', key, '-storepass:env', 'KF_TEMP_PASS', '-keypass:env', 'KF_TEMP_PASS',
            '-alias', 'localtest', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '2', '-dname', 'CN=Disposable KF Test', env=env)
        for label, source in [('seed', args.seed), ('previous', args.previous), ('release', APK)]:
            if not source:
                continue
            signed = Path(folder) / (label + '.apk')
            run(SIGNER, 'sign', '--ks', key, '--ks-pass', 'env:KF_TEMP_PASS', '--out', signed, source.resolve(), env=env)
            run(SIGNER, 'verify', signed)
            if label == 'release':
                validate(signed)
                if args.keep_test_apk:
                    shutil.copyfile(signed, args.out / f'KF-Mobile-1.2.1-{count}-test.apk')
            if 'Success' not in adb('install', '-r', signed):
                raise ValueError('Installation failed')
            if label == 'seed':
                adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
                adb('shell', 'wm', 'dismiss-keyguard')
                adb('shell', 'cmd', 'statusbar', 'collapse')
                started = adb('shell', 'am', 'start', '-W', '-n', PACKAGE + '/app.kf.bench.BenchActivity')
                if 'Status: ok' not in started:
                    raise ValueError('Offline fixture failed to start')
                find('社区动态')
                find('山间游记 1', tap=True)
                find('旅途记录 1 · 段落 0')
                find('收藏到本机', tap=True)
                find('取消收藏')
                adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
                time.sleep(2)
                continue
            for launch in range(2):
                adb('shell', 'am', 'force-stop', PACKAGE)
                result = adb('shell', 'am', 'start', '-W', '-n', PACKAGE + '/.MainActivity')
                if 'Status: ok' not in result:
                    raise ValueError('Startup failed')
                if args.seed:
                    find('社区动态')
                    find('收藏', tap=True)
                    find('我的收藏')
                    find('山间游记 1', tap=True)
                    find('旅途记录 1 · 段落 0')
                else:
                    find('登录绯月')
                    find('用户名')
                if not adb('shell', 'pidof', PACKAGE):
                    raise ValueError('App terminated')
                print(label, launch + 1, re.findall('TotalTime: [0-9]+', result), flush=True)
            if label == 'release':
                screen = 'release-offline.png' if args.seed else 'release-login.png'
                (args.out / screen).write_bytes(subprocess.check_output(['adb', '-s', args.serial, 'exec-out', 'screencap', '-p']))
                (args.out / 'smoke.json').write_text(json.dumps({'versionCode': count, 'unsigned': sha(APK),
                    'offlineSeed': sha(args.seed) if args.seed else None,
                    'testSigned': sha(signed), 'previous': sha(args.previous) if args.previous else None,
                    'api': adb('shell', 'getprop', 'ro.build.version.sdk')}, indent=2) + '\n', encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['archive', 'smoke'])
    parser.add_argument('--revision')
    parser.add_argument('--out', type=Path, default=ROOT / '.local/release-check')
    parser.add_argument('--serial', default='')
    parser.add_argument('--keep-test-apk', action='store_true', help='Keep only the installable test-signed APK, never its key')
    parser.add_argument('--previous', type=Path)
    parser.add_argument('--seed', type=Path, help='Offline fixture APK built from the v1.0.0 export, requires --previous')
    options = parser.parse_args()
    (archive if options.action == 'archive' else smoke)(options)
