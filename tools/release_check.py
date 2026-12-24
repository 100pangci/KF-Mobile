"""Validate the actual Release APK. The smoke test uses only disposable credentials on an empty AVD."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import time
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
    if f"package: name='{PACKAGE}' versionCode='{count}' versionName='1.1.0'" not in info or 'application-debuggable' in info:
        raise ValueError('Invalid Release metadata')
    with zipfile.ZipFile(apk) as z:
        for abi in ['arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64']:
            if z.getinfo(f'lib/{abi}/libsqliteJni.so').file_size <= 0:
                raise ValueError('Missing SQLite library')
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
    digest = sha(APK)
    meta = {'revision': revision, 'versionCode': count, 'apkSha256': digest, 'bytes': APK.stat().st_size,
            'files': {p.name: sha(p) for p in files}}
    args.out.mkdir(parents=True, exist_ok=True)
    name = f'r8-{revision[:12]}-{digest[:16]}'
    manifest = args.out / (name + '.json')
    manifest.write_text(json.dumps(meta, indent=2) + '\n', encoding='utf8')
    with zipfile.ZipFile(args.out / (name + '.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        for p in files + [manifest]:
            z.write(p, p.name)
    print(revision, count, digest, APK.stat().st_size)


def smoke(args):
    count = validate(APK)
    if not re.fullmatch('emulator-[0-9]+', args.serial):
        raise ValueError('Use a disposable emulator')

    def adb(*cmd):
        return run('adb', '-s', args.serial, *cmd)

    if adb('shell', 'getprop', 'ro.kernel.qemu') != '1' or 'package:' + PACKAGE in adb('shell', 'pm', 'list', 'packages').splitlines():
        raise ValueError('Requires an emulator without KF Mobile installed')
    args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as folder:
        key = Path(folder) / 'temporary.jks'
        env = dict(os.environ, KF_TEMP_PASS=secrets.token_hex(20))
        run('keytool', '-genkeypair', '-keystore', key, '-storepass:env', 'KF_TEMP_PASS', '-keypass:env', 'KF_TEMP_PASS',
            '-alias', 'localtest', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '2', '-dname', 'CN=Disposable KF Test', env=env)
        for label, source in ([('previous', args.previous)] if args.previous else []) + [('release', APK)]:
            signed = Path(folder) / (label + '.apk')
            run(SIGNER, 'sign', '--ks', key, '--ks-pass', 'env:KF_TEMP_PASS', '--out', signed, source.resolve(), env=env)
            run(SIGNER, 'verify', signed)
            if label == 'release':
                validate(signed)
            if 'Success' not in adb('install', '-r', signed):
                raise ValueError('Installation failed')
            for launch in range(2):
                adb('shell', 'am', 'force-stop', PACKAGE)
                result = adb('shell', 'am', 'start', '-W', '-n', PACKAGE + '/.MainActivity')
                if 'Status: ok' not in result:
                    raise ValueError('Startup failed')
                for _ in range(8):
                    time.sleep(1)
                    xml = adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
                    if '登录绯月' in xml and '用户名' in xml and PACKAGE in xml:
                        break
                else:
                    raise ValueError('Login UI unavailable')
                if not adb('shell', 'pidof', PACKAGE):
                    raise ValueError('App terminated')
                print(label, launch + 1, re.findall('TotalTime: [0-9]+', result), flush=True)
            if label == 'release':
                (args.out / 'release-login.png').write_bytes(subprocess.check_output(['adb', '-s', args.serial, 'exec-out', 'screencap', '-p']))
                (args.out / 'smoke.json').write_text(json.dumps({'versionCode': count, 'unsigned': sha(APK),
                    'testSigned': sha(signed), 'previous': sha(args.previous) if args.previous else None,
                    'api': adb('shell', 'getprop', 'ro.build.version.sdk')}, indent=2) + '\n', encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['archive', 'smoke'])
    parser.add_argument('--revision')
    parser.add_argument('--out', type=Path, default=ROOT / '.local/release-check')
    parser.add_argument('--serial', default='')
    parser.add_argument('--previous', type=Path)
    options = parser.parse_args()
    (archive if options.action == 'archive' else smoke)(options)
