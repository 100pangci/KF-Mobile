"""Exercise the Perfetto query without installing Perfetto or collecting live traces."""

import sqlite3
import unittest

from trace_summary import SQL, aggregate


class TraceSummaryTest(unittest.TestCase):
    def test_counts_only_complete_frames_in_the_benchmark_process_and_thread(self):
        db = sqlite3.connect(':memory:')
        self.addCleanup(db.close)
        db.executescript("""
            CREATE TABLE process(upid, pid, name);
            CREATE TABLE thread(utid, upid, tid, name);
            CREATE TABLE thread_track(id, utid);
            CREATE TABLE slice(track_id, name, dur);
            INSERT INTO process VALUES (1, 10, 'app.kf.mobile.bench'), (2, 12, 'other');
            INSERT INTO thread VALUES (1, 1, 10, 'main'), (2, 1, 11, 'RenderThread'), (3, 2, 12, 'main');
            INSERT INTO thread_track VALUES (1, 1), (2, 2), (3, 3);
            INSERT INTO slice VALUES (1, 'Choreographer#doFrame 42', 2000000), (1, 'traversal', 1400000),
                (2, 'DrawFrames 42', 3000000), (2, 'DrawFrame', 500000), (2, 'DrawFrames', -1),
                (3, 'traversal', 60000000), (1, 'DrawFrame', 4000000), (2, 'traversal', 500000);
        """)
        self.assertEqual(dict((name, (n, dt)) for name, n, dt in db.execute(SQL)),
                         {'doFrame': (1, 2.0), 'traversal': (1, 1.4), 'draw': (2, 3.5)})

    def test_medians_use_per_trace_totals_and_reject_incomplete_runs(self):
        base = {'doFrame': (2, 4.0), 'traversal': (2, 2.0), 'draw': (1, 3.0)}
        self.assertEqual(aggregate([base, {**base, 'draw': (4, 9.0)}])['draw'],
                         {'medianCalls': 2.5, 'medianTotalMs': 6.0})
        self.assertRaises(ValueError, aggregate, [base, {'doFrame': (2, 4.0)}])
        self.assertRaises(ValueError, aggregate, [])
