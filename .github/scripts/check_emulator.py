"""Count ANR events on the ephemeral CI device. Never publish logcat or process details."""
import re
import subprocess


def count_anrs(events):
    names = []
    for line in events.splitlines():
        if not line.lstrip().startswith('['):
            continue
        match = re.match(r'\[\s*\d+,\s*\d+,\s*([^,\]]+),', line.lstrip())
        if not match:
            raise ValueError('Unrecognized Android ANR event')
        names.append(match.group(1))
    application = sum(name.startswith('app.kf.') for name in names)
    return application, len(names) - application


def main():
    result = subprocess.run(['adb', 'shell', 'logcat', '-b', 'events', '-d', '-v', 'raw', '-s', 'am_anr:V'],
                            capture_output=True, encoding='utf-8', errors='replace', timeout=30, check=True)
    application, other = count_anrs(result.stdout)
    print(f'ANR events in device buffer · application {application} · other {other}')
    if application:
        raise SystemExit('Android reported an unresponsive KF process')


if __name__ == '__main__':
    main()
