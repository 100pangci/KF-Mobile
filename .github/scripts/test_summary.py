"""Publish only test counts, never the device identifier, case text or standard output."""

import os
import sys
from pathlib import Path
from xml.etree import ElementTree


def totals(folder):
    counts = dict.fromkeys(('tests', 'failures', 'errors', 'skipped'), 0)
    for file in folder.rglob('TEST-*.xml'):
        root = ElementTree.parse(file).getroot()
        # AGP groups suites by device. Gradle host tests write one file per suite.
        if root.tag not in ('testsuite', 'testsuites'):
            raise ValueError('Unrecognized test report')
        for name in counts:
            counts[name] += int(root.attrib[name])
    return counts


if __name__ == '__main__':
    job = sys.argv[1]
    folder = {'host': 'test-results/testAndroidHostTest', 'device': 'outputs/androidTest-results/connected'}[job]
    counts = totals(Path('shared/build') / folder)
    line = f"Android {job} · " + ' · '.join(f'{value} {name}' for name, value in counts.items())
    print(line)
    if 'GITHUB_STEP_SUMMARY' in os.environ:
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as out:
            print(line, file=out)
    if counts['tests'] <= 0 or any(counts[key] for key in ('failures', 'errors', 'skipped')):
        raise SystemExit('Expected a complete passing test suite')
