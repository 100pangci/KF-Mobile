"""Rebuild four unsigned APKs from the exact same Git export, leaving the checkout untouched."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True).strip()


def measure(path):
    result = {'bytes': path.stat().st_size, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
    with zipfile.ZipFile(path) as apk:
        for item in apk.infolist():
            name = item.filename
            group = ('dex' if name.endswith('.dex') else 'native' if name.startswith('lib/') else
                     'resources' if name.startswith('res/') or name == 'resources.arsc' else 'other')
            result[group] = result.get(group, 0) + item.compress_size
    result['overhead'] = result['bytes'] - sum(result[key] for key in ('dex', 'native', 'resources', 'other'))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--reference', type=Path)
    args = parser.parse_args()
    revision = git('rev-parse', 'HEAD')
    count = git('rev-list', '--count', revision)
    if git('rev-parse', '--is-shallow-repository') != 'false':
        raise SystemExit('Full history required')
    out = ROOT / '.local' / 'apk-study' / revision
    src = out / 'source'
    out.mkdir(parents=True, exist_ok=True)
    archive = out / 'source.zip'
    git('archive', '--format=zip', '--add-virtual-file=version-code.txt:' + count, '-o', str(archive), revision)
    with zipfile.ZipFile(archive) as z:
        z.extractall(src)
    wrapper = 'gradlew.bat' if os.name == 'nt' else 'gradlew'
    (src / wrapper).chmod(0o755)
    results = {'commit': revision, 'versionCode': int(count)}
    if args.reference:
        results['v1.0.0'] = measure(args.reference)
    for stage in 'ABCD':
        cmd = [str(src / wrapper), '-Pkotlin.compiler.execution.strategy=in-process', '--max-workers=4']
        if args.offline:
            cmd.append('--offline')
        if stage != 'D':
            cmd.extend(['-I', 'tools/compare-apk.init.gradle', '-PkfCompare=' + stage])
        with (out / (stage + '.log')).open('wb') as log:
            subprocess.run([*cmd, ':androidApp:assembleRelease'], cwd=src, check=True, stdout=log, stderr=subprocess.STDOUT)
        path = out / (stage + '.apk')
        shutil.copyfile(src / 'androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk', path)
        results[stage] = measure(path)
        print(stage, results[stage]['bytes'], flush=True)
        (out / 'sizes.json').write_text(json.dumps(results, indent=2) + '\n', encoding='utf-8')
    subprocess.run(['python' if os.name == 'nt' else 'python3', '-B', 'tools/release_check.py', 'archive', '--revision', revision,
                    '--out', str(out / 'diagnostics')], cwd=src, check=True)


if __name__ == '__main__':
    main()
