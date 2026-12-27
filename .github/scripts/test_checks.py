"""Offline cases for the two Android job checks, using only synthetic inputs."""
import contextlib
import io
import os
import sys
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import check_emulator
import test_summary


class CheckTests(unittest.TestCase):
    def test_only_a_unique_system_anr_can_receive_wait_in_upgrade_smoke(self):
        with patch.dict(os.environ, ANDROID_HOME='synthetic'), patch.object(sys, 'path', [str(Path(__file__).resolve().parents[2] / 'tools')] + sys.path):
            from release_check import system_anr
        system = 'mCurrentFocus=Window{7eda2c1 u0 Application Not Responding: com.android.systemui}'
        app = system.replace('com.android.systemui', 'app.kf.mobile')
        self.assertTrue(system_anr('ignored\n  ' + system))
        for invalid in (app, system + '\n' + app, system.replace('u0', 'u1'), system[:-1],
                        system.replace('systemui', 'systemui.other'), 'unknown'):
            self.assertFalse(system_anr(invalid))

    def test_application_anr_fails_without_exposing_event_details(self):
        with patch('check_emulator.subprocess.run') as run, contextlib.redirect_stdout(io.StringIO()) as output:
            run.return_value.stdout = ('--------- beginning of events\n'
                                       '[0,123,app.kf.mobile.shared.test,0,synthetic reason]\n'
                                       '[0,124,app.kf.mobile:service,0,synthetic reason]\n'
                                       '[0,125,com.android.systemui,0,synthetic reason]')
            with self.assertRaisesRegex(SystemExit, 'unresponsive KF process'):
                check_emulator.main()
        self.assertIn('application 2', output.getvalue())
        self.assertIn('other 1', output.getvalue())
        self.assertNotIn('synthetic', output.getvalue())
        self.assertNotIn('app.kf', output.getvalue())

    def test_empty_buffer_and_unrelated_process(self):
        self.assertEqual((0, 0), check_emulator.count_anrs(''))
        self.assertEqual((0, 1), check_emulator.count_anrs(' [0,123,com.example.app.kf.test,0,timeout]'))

    def test_unrecognized_anr_event_fails_closed(self):
        with self.assertRaisesRegex(ValueError, 'Unrecognized Android ANR event'):
            check_emulator.count_anrs('[0,missing]')

    def test_aggregates_report_roots_once_and_preserves_failures_and_skips(self):
        with tempfile.TemporaryDirectory() as path:
            root = Path(path)
            self.assertEqual(0, test_summary.totals(root)['tests'])
            report = '<testsuite tests="3" failures="1" errors="0" skipped="1"/>'
            (root / 'TEST-host.xml').write_text(report, encoding='utf-8')
            (root / 'TEST-device.xml').write_text(
                '<testsuites tests="4" failures="1" errors="1" skipped="1">' + report + '</testsuites>', encoding='utf-8')
            self.assertEqual(dict(tests=7, failures=2, errors=1, skipped=2), test_summary.totals(root))
