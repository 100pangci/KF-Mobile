"""Validate Macrobenchmark output and print aggregate numbers without device identifiers."""

import argparse
import json
import math
from pathlib import Path


def percentile(samples, fraction):
    ordered = sorted(samples)
    index = fraction * (len(ordered) - 1)
    low, high = math.floor(index), math.ceil(index)
    return round(ordered[low] + (ordered[high] - ordered[low]) * (index - low), 2)


def percentiles(samples):
    return {label: percentile(samples, q) for label, q in (("p50", 0.5), ("p95", 0.95), ("p99", 0.99))}


def summarize(path, minimum, *, check_traces=False):
    if minimum < 1:
        raise ValueError("At least one run is required")
    data = json.loads(path.read_text(encoding="utf-8"))
    required = {
        "coldStart": ("timeToInitialDisplayMs", "timeToFullDisplayMs"),
        "openTopic": ("KFOpenFirstMs",),
        "backToList": ("KFBackFirstMs",),
        "scrollTopic": (),
    }
    result = {}
    traces = set()
    for test in data["benchmarks"]:
        if test["className"] != "app.kf.benchmark.ReaderBenchmark":
            continue
        name = test["name"]
        if name not in required:
            continue
        if name in result:
            raise ValueError(f"Duplicate test {name}")
        metrics = test["metrics"]
        runs = test["repeatIterations"]
        if runs < minimum:
            raise ValueError(f"{name} needs at least {minimum} measured runs")
        if check_traces:
            outputs = [item["filename"] for item in test["profilerOutputs"] if item["type"] == "PerfettoTrace"]
            if len(outputs) != runs:
                raise ValueError(f"Incomplete traces for {name}")
            for filename in outputs:
                trace = path.parent / filename
                if (filename != trace.name or trace.suffix != ".perfetto-trace" or filename in traces
                        or not trace.is_file() or trace.stat().st_size == 0):
                    raise ValueError(f"Invalid or missing trace for {name}")
                traces.add(filename)
        requests = metrics["KFRequestCount"]["runs"]
        if requests != [0] * runs:
            raise ValueError(f"Unexpected requests in {name}: {requests}")
        totals = {"iterations": runs, "requests": 0}
        for key in required[name]:
            times = metrics[key]["runs"]
            if len(times) != runs or not all(math.isfinite(t) and t > 0 for t in times):
                raise ValueError(f"Incomplete timings for {key}")
            totals[key] = percentiles(times)
        if name != "coldStart":
            samples = test["sampledMetrics"]
            counts = metrics["frameCount"]["runs"]
            if len(counts) != runs or min(counts) < 1:
                raise ValueError(f"Missing frame data for {name}")
            totals["frames"] = int(sum(counts))
            for key in ("frameDurationCpuMs", "frameOverrunMs"):
                groups = samples[key]["runs"]
                if [len(group) for group in groups] != counts or not all(math.isfinite(v) for g in groups for v in g):
                    raise ValueError(f"Mismatched frame counts for {key}")
                values = [v for group in groups for v in group]
                totals[key] = percentiles(values)
                if key == "frameOverrunMs":
                    totals["missed"] = sum(v > 0 for v in values)
                    totals["missedPercent"] = round(100 * totals["missed"] / len(values), 2)
        result[name] = totals
    if required.keys() != result.keys():
        raise ValueError(f"Missing scenarios: {required.keys() - result.keys()}")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("--minimum", type=int, default=10)
    args = parser.parse_args()
    print(json.dumps(summarize(args.report, args.minimum), indent=2, sort_keys=True))
