"""Build pinned, unsigned inputs for the offline Release upgrade test, outside the working tree."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SEED = '13ae43eab3e0732bfb8071d91cf1db2ec9c6c9f1'
PREVIOUS = '1b07d0742e3b4ed4ce96a855876b94fe09da5133'


def build(folder, out, revision, offline):
    count = subprocess.check_output(['git', 'rev-list', '--count', revision], cwd=ROOT, text=True).strip()
    if revision == PREVIOUS and count != '134':
        raise ValueError('Full v1.1 history required')
    archive = folder / 'source.zip'
    subprocess.run(['git', 'archive', '--format=zip', '-o', archive, revision], cwd=ROOT, check=True)
    with zipfile.ZipFile(archive) as files:
        files.extractall(folder)
    (folder / 'version-code.txt').write_text(count + '\n', encoding='ascii')
    command = ['gradlew.bat'] if os.name == 'nt' else ['sh', 'gradlew']
    command += ['--no-daemon', '--max-workers=2', '-Pkotlin.compiler.execution.strategy=in-process']
    if offline:
        command.append('--offline')
    if revision == SEED:
        command += ['-I', ROOT / 'tools/upgrade-seed.init.gradle', '-PkfBenchmark=v4', ':benchApp:assembleBenchmark']
        artifact = 'benchApp/build/outputs/apk/benchmark/benchApp-benchmark-unsigned.apk'
        name = 'seed.apk'
    else:
        command.append(':androidApp:assembleRelease')
        artifact = 'androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk'
        name = 'previous.apk'
    subprocess.run(command, cwd=folder, check=True)
    shutil.copyfile(folder / artifact, out / name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    for pinned in (SEED, PREVIOUS):
        with tempfile.TemporaryDirectory(dir=args.out) as export:
            build(Path(export).resolve(), args.out, pinned, args.offline)
