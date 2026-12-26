"""Build disposable offline hosts with the original serializers and Android Keystore implementation."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = '''package app.kf.bench

import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.Target
import kotlinx.serialization.json.Json

internal fun seed(app: android.app.Application) {
    val files = AndroidFiles(app)
    val slot = files.accountSlot(71)
    if (files.readRecords(slot) != null) return
    val topic = Topic(TopicRef(1, "abc"), "山间游记 1")
    val mail = Draft(Target(Operation.Mail), "旅行计划", "虚构的旧信", recipient = "示例")
    val rows = listOf(Draft(Target(Operation.Transfer)), mail, mail.copy(body = "另一封虚构旧信"),
        Draft(Target(Operation.Buy, topic = topic.ref)), Draft(Target(Operation.Reply, 1, topic.ref), body = "旧山景[img]https://example.org/p.jpg[/img]"),
        Draft(Target(Operation.Claim)), Draft(Target(Operation.New, 1), title = "游记", body = "虚构旧创作"))
    val draft = mail.copy(title = "普通草稿", body = "新内容仍可编辑")
    val data = AccountData(1, bookmarks = listOf(topic), history = listOf(Visit(topic, 1)),
        preferences = AccountPreferences(images = ImagePolicy.TextOnly), SEED_ROWS)
    files.writeRecords(slot, Json.encodeToString(data).encodeToByteArray())
}
'''
ROWS = '''drafts = listOf(draft), attempts = rows.mapIndexed { i, row ->
        Attempt("sample-$i", row.target, row.takeIf { it.target.operation.writing }, packet = row.target.operation == Operation.New)
    } + Attempt("paid", Target(Operation.Buy, topic = topic.ref, post = PostId.Original, floor = 0), price = 10, paid = true)'''


def build(output, revision, variant):
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        root = Path(tmp)
        archive = root / 'src.zip'
        subprocess.run(['git', 'archive', '--format=zip', '-o', archive, revision], cwd=ROOT, check=True)
        with zipfile.ZipFile(archive) as z:
            z.extractall(root)
        src = root / 'benchApp/src/main/kotlin/app/kf/bench'
        activity = src / 'BenchActivity.kt'
        code = activity.read_text(encoding='utf8')
        assert code.count('val model = createModel') == 1
        activity.write_text(code.replace('val model = createModel', 'init { seed(app) }\n    val model = createModel'), encoding='utf8')
        rows = ROWS if variant == 'v6' else 'drafts = listOf(draft) + rows.map { it.copy(pending = true) }'
        (src / 'Seed.kt').write_text(SOURCE.replace('SEED_ROWS', rows), encoding='utf8')
        init = root / 'seed.gradle'
        init.write_text((ROOT / 'tools/upgrade-seed.init.gradle').read_text(encoding='utf8').replace("'v4'", repr(variant)), encoding='utf8')
        gradle = [str(root / 'gradlew.bat')] if os.name == 'nt' else ['sh', 'gradlew']
        subprocess.run(gradle + ['-I', str(init), '-PkfBenchmark=' + variant, '--max-workers=2',
                                ':benchApp:assembleBenchmark'], cwd=root, check=True)
        shutil.copyfile(root / 'benchApp/build/outputs/apk/benchmark/benchApp-benchmark-unsigned.apk', output / (variant + '.apk'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    build(args.out.resolve(), '1b07d0742e3b4ed4ce96a855876b94fe09da5133', 'v5')
    build(args.out.resolve(), 'c702478c0dcac91ac5ad78fce9304ecf6b08f050', 'v6')
