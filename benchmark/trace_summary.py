"""Summarize UI and RenderThread slices from validated local Macrobenchmark traces."""

import argparse
import json
from pathlib import Path
from statistics import median

from summarize import summarize


SQL = """
WITH selected AS (
    SELECT CASE
        WHEN t.tid = p.pid AND s.name GLOB 'Choreographer#doFrame*' THEN 'doFrame'
        WHEN t.tid = p.pid AND s.name = 'traversal' THEN 'traversal'
        WHEN t.name = 'RenderThread' AND s.name GLOB 'DrawFrame*' THEN 'draw'
    END AS section, s.dur AS duration
    FROM slice AS s
    JOIN thread_track AS tt ON s.track_id = tt.id
    JOIN thread AS t USING (utid)
    JOIN process AS p USING (upid)
    WHERE p.name = 'app.kf.mobile.bench' AND s.dur > 0
)
SELECT section, count(*) AS calls, sum(duration) / 1e6 AS total_ms
FROM selected WHERE section IS NOT NULL GROUP BY section
"""


def measure(trace, processor):
    with processor(trace) as tp:
        return {r.section: (r.calls, r.total_ms) for r in tp.query(SQL)}


def aggregate(runs):
    # Each iteration has the same weight. An absent slice is not a zero-cost frame.
    if not runs or any(set(run) != {'doFrame', 'traversal', 'draw'} for run in runs):
        raise ValueError('Missing UI or RenderThread slices, check trace configuration')
    return {section: {'medianCalls': median(run[section][0] for run in runs),
                      'medianTotalMs': round(median(run[section][1] for run in runs), 2)}
            for section in ('doFrame', 'traversal', 'draw')}


def analyze(report, processor):
    timing = summarize(report, minimum=10, check_traces=True)
    result = {}
    for test in json.loads(report.read_text(encoding='utf-8'))['benchmarks']:
        name = test['name']
        if test['className'] != 'app.kf.benchmark.ReaderBenchmark' or name not in timing:
            continue
        runs = [measure(report.parent / output['filename'], processor) for output in test['profilerOutputs']
                if output['type'] == 'PerfettoTrace']
        result[name] = {'iterations': len(runs), **aggregate(runs)}
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('report', type=Path)
    parser.add_argument('--processor', required=True, type=Path, help='Path to a local trace_processor_shell')
    args = parser.parse_args()
    if not args.processor.is_file():
        parser.error('Trace Processor executable not found')
    from perfetto.trace_processor import TraceProcessor, TraceProcessorConfig

    config = TraceProcessorConfig(bin_path=str(args.processor.resolve()))
    print(json.dumps(analyze(args.report, lambda path: TraceProcessor(trace=str(path), config=config)),
                     indent=2, sort_keys=True))
