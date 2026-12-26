"""Host-only checks for the measurement scripts. No SDK or connected device needed."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, call

from run import Device, TARGET, TEST, check_memory
from summarize import summarize


class ResultsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "report.json"
        self.cases = []
        for name, keys in (("coldStart", ["timeToInitialDisplayMs", "timeToFullDisplayMs"]),
                           ("openTopic", ["KFOpenFirstMs"]), ("backToList", ["KFBackFirstMs"]), ("scrollTopic", [])):
            metrics = {key: {"runs": [1, 2]} for key in keys}
            metrics["KFRequestCount"] = {"runs": [0, 0]}
            traces = []
            for i in range(2):
                file = self.path.with_name(f"{name}-{i}.perfetto-trace")
                file.write_bytes(b"fixture")
                traces.append({"type": "PerfettoTrace", "filename": file.name})
            case = {"className": f"{TEST}.ReaderBenchmark", "name": name, "metrics": metrics,
                    "repeatIterations": 2, "profilerOutputs": traces}
            if name != "coldStart":
                metrics["frameCount"] = {"runs": [1, 3]}
                case["sampledMetrics"] = {
                    "frameDurationCpuMs": {"runs": [[1], [2, 3, 4]]},
                    "frameOverrunMs": {"runs": [[1], [-2, 0, -1]]},
                }
            self.cases.append(case)

    def report(self, minimum=2):
        self.path.write_text(json.dumps({"benchmarks": self.cases}), encoding="utf-8")
        return summarize(self.path, minimum, check_traces=True)

    def test_percentiles_and_misses_weight_each_frame_equally(self):
        row = self.report()["scrollTopic"]
        self.assertEqual(row["frameDurationCpuMs"], {"p50": 2.5, "p95": 3.85, "p99": 3.97})
        self.assertEqual((row["frames"], row["missed"], row["missedPercent"]), (4, 1, 25))

    def test_requires_complete_scenarios_and_enough_runs(self):
        self.assertRaises(ValueError, self.report, 10)
        self.cases.append(self.cases[0])
        self.assertRaises(ValueError, self.report)
        self.cases = self.cases[:3]
        self.assertRaises(ValueError, self.report)

    def test_rejects_request_or_bad_timing(self):
        metrics = self.cases[0]["metrics"]
        metrics["KFRequestCount"]["runs"][1] = 1
        self.assertRaises(ValueError, self.report)
        metrics["KFRequestCount"]["runs"][1] = 0
        for invalid in ([1], [0, 1], [1, float("nan")]):
            metrics["timeToFullDisplayMs"]["runs"] = invalid
            self.assertRaises(ValueError, self.report)

    def test_rejects_mismatched_frame_groups(self):
        self.cases[1]["metrics"]["frameCount"]["runs"] = [2, 2]
        self.assertRaises(ValueError, self.report)

    def test_rejects_missing_empty_or_reused_trace(self):
        outputs = self.cases[0]["profilerOutputs"]
        path = self.path.parent / outputs[1]["filename"]
        path.write_bytes(b"")
        self.assertRaises(ValueError, self.report)
        path.unlink()
        self.assertRaises(ValueError, self.report)
        outputs[1] = outputs[0]
        self.assertRaises(ValueError, self.report)

    def test_memory_sample_order_reading_pages_and_requests(self):
        phases = ["home"]
        for i in range(10):
            phases.extend([f"scroll{i}", f"back{i}"])
        phases.extend(["idle5s", "idle30s"])
        samples = [f"{p} pssKiB=100 pages={int(p.startswith('scroll'))} requests=0" for p in phases]
        self.assertEqual(check_memory(samples), [100] * 23)
        self.assertRaises(ValueError, check_memory, samples[:-1])
        for invalid in (samples[-2], samples[-1].replace("pages=0", "pages=1"), samples[-1].replace("requests=0", "requests=1")):
            self.assertRaises(ValueError, check_memory, samples[:-1] + [invalid])


class CleanupTest(unittest.TestCase):
    def setUp(self):
        self.device = Mock(spec=Device)
        self.device.folder = Path("fixtures")
        self.device.shell.side_effect = ["package:app.kf.mobile", "free", "1", "", ""]

    def test_existing_fixture_is_left_untouched(self):
        self.device.shell.side_effect = [f"package:{TARGET}"]
        self.assertRaises(RuntimeError, Device.run, self.device)
        self.device.adb.assert_not_called()

    def test_reader_upgrade_installs_v2_first_and_checks_migration_before_reset(self):
        self.device.shell.side_effect = ["package:app.kf.mobile", "free", "1", "Success", "", ""]
        self.device.instrument.return_value = []
        with unittest.mock.patch('builtins.print'):
            Device.run(self.device, reader_upgrade=True)
        self.assertEqual(self.device.mock_calls, [
            call.shell('pm', 'list', 'packages', 'app.kf'),
            call.shell('wm', 'user-rotation'),
            call.shell('settings', 'get', 'system', 'user_rotation'),
            call.adb('install', '-t', self.device.folder / 'test.apk'),
            call.adb('install', '-t', self.device.folder / 'v2.apk'),
            call.measure('v2'),
            call.instrument('bookmark', 'FixtureChecks#createLegacyBookmark'),
            call.adb('install', '-t', '-r', self.device.folder / 'v3.apk'),
            call.instrument('migration', 'FixtureChecks#verifyReaderUpgrade'),
            call.shell('pm', 'clear', TARGET),
            call.measure('v3'),
            call.instrument('navigation', 'FixtureChecks#thirtyTopicsWithRefreshRotationAndSlowResponses'),
            call.adb('uninstall', TARGET),
            call.adb('uninstall', TEST),
            call.shell('wm', 'user-rotation', 'lock', '1'),
            call.shell('wm', 'user-rotation', 'free'),
        ])

    def test_partial_install_only_removes_own_package(self):
        self.device.adb.side_effect = ["Success", RuntimeError("install failed"), "Success"]
        self.assertRaisesRegex(RuntimeError, "install failed", Device.run, self.device)
        self.assertEqual(self.device.adb.call_args_list[2:], [call("uninstall", TEST)])

    def test_ui_upgrade_measures_both_revisions_and_verifies_saved_data_before_reset(self):
        self.device.shell.side_effect = ["package:app.kf.mobile", "free", "1", "Success", "", ""]
        self.device.instrument.return_value = []
        with unittest.mock.patch('builtins.print'):
            Device.run(self.device, ui_upgrade=True)
        self.device.assert_has_calls([
            call.adb('install', '-t', self.device.folder / 'v3.apk'),
            call.measure('v3'),
            call.instrument('bookmark', 'FixtureChecks#createLegacyBookmark'),
            call.adb('install', '-t', '-r', self.device.folder / 'v4.apk'),
            call.instrument('migration', 'FixtureChecks#verifyReaderUpgrade'),
            call.shell('pm', 'clear', TARGET),
            call.measure('v4'),
            call.instrument('navigation', 'FixtureChecks#thirtyTopicsWithRefreshRotationAndSlowResponses'),
        ])

    def test_release_upgrade_uses_the_last_published_sources_and_the_dedicated_host(self):
        from run import versions_for
        self.assertEqual({4: 'baseline4', 5: 'v5'}, versions_for(release_upgrade=True))
        self.assertEqual({5: 'baseline5', 6: 'v6'}, versions_for(v12=True))
        self.device.shell.side_effect = ['package:app.kf.mobile', 'free', '1', 'Success', '', '']
        with unittest.mock.patch('builtins.print'):
            Device.run(self.device, release_upgrade=True)
        self.assertEqual([call('v4'), call('v5')], self.device.measure.call_args_list)
        self.device.instrument.assert_any_call('migration', 'FixtureChecks#verifyReaderUpgrade')
        self.device.adb.assert_any_call('install', '-t', '-r', self.device.folder / 'v5.apk')

    def test_new_first_reverses_measurement_only_and_upgrades_the_old_install(self):
        self.device.shell.side_effect = ['package:app.kf.mobile', 'free', '1', 'Success', '', '']
        with unittest.mock.patch('builtins.print'):
            Device.run(self.device, release_upgrade=True, new_first=True)
        self.assertEqual(self.device.measure.call_args_list, [call('v5'), call('v4')])
        self.device.assert_has_calls([
            call.adb('install', '-t', self.device.folder / 'v5.apk'),
            call.measure('v5'),
            call.adb('uninstall', TARGET),
            call.adb('install', '-t', self.device.folder / 'v4.apk'),
            call.measure('v4'),
            call.instrument('bookmark', 'FixtureChecks#createLegacyBookmark'),
            call.adb('install', '-t', '-r', self.device.folder / 'v5.apk'),
            call.instrument('migration', 'FixtureChecks#verifyReaderUpgrade'),
            call.shell('pm', 'clear', TARGET),
            call.instrument('navigation', 'FixtureChecks#thirtyTopicsWithRefreshRotationAndSlowResponses'),
            call.adb('uninstall', TARGET),
            call.adb('uninstall', TEST),
        ])

    def test_new_first_measurement_failure_still_removes_only_the_test_packages(self):
        self.device.measure.side_effect = RuntimeError('measurement failed')
        with self.assertRaisesRegex(RuntimeError, 'measurement failed'):
            Device.run(self.device, release_upgrade=True, new_first=True)
        self.assertEqual(self.device.adb.call_args_list, [
            call('install', '-t', self.device.folder / 'test.apk'),
            call('install', '-t', self.device.folder / 'v5.apk'),
            call('uninstall', TARGET), call('uninstall', TEST),
        ])
        self.assertEqual(self.device.shell.call_args_list[-1], call('wm', 'user-rotation', 'free'))

    def test_failed_uninstall_still_attempts_other_cleanup(self):
        self.device.measure.side_effect = RuntimeError("measurement failed")
        self.device.adb.side_effect = ["Success", "Success", RuntimeError("uninstall failed"), "Success"]
        self.assertRaisesRegex(RuntimeError, "uninstall failed", Device.run, self.device)
        self.assertEqual(self.device.adb.call_args_list[2:], [call("uninstall", TARGET), call("uninstall", TEST)])
        self.assertEqual(self.device.shell.call_args_list[-2:], [call("wm", "user-rotation", "lock", "1"),
                                                               call("wm", "user-rotation", "free")])
