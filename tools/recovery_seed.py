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

# Written by the unchanged 223 serializers. Only the offline benchmark host receives these fixtures.
ROUND3 = '''
    val edit = Target(Operation.Edit, 1, topic.ref, MemberRef(71), PostId.Reply(44))
    val a = Draft(edit, body = "附件未核实的旧版", originals = listOf(31, 32), removed = setOf(32))
    val move = Target(Operation.Move, topic = topic.ref)
    val reply = Draft(Target(Operation.Reply, 1, topic.ref), body = "等待本人新楼")
    val prior = Attempt("prior", reply.target, reply, origin = "1.2.1", state = ResultState.Checking,
        checks = 2, replyCheck = ReplyCheck(71, PageKey.Read(topic.ref), PostId.Reply(40)))
    val pause = ReadLimits(until = 4102444800000L)
    val other = files.accountSlot(72)
    files.writeRecords(other, Json.encodeToString(AccountData(1, drafts = listOf(mail.copy(title = "隔离草稿")))).encodeToByteArray())
'''
ROUND3_ROWS = '''drafts = listOf(draft, a.copy(body = "仍在创作", files = 2)), readLimits = pause,
        attempts = listOf(
            Attempt("mail-a", mail.target, mail, origin = "1.2.1", state = ResultState.Unverifiable, archived = true,
                mailCheck = MailCheck(71, listOf(10), true)),
            Attempt("mail-b", mail.target, mail.copy(body = "不同的正文"), origin = "1.2.1", state = ResultState.Checking,
                mailCheck = MailCheck(71, listOf(10), true)),
            prior, prior.copy(id = "last", creation = reply.copy(body = "末次读取中断"), checkingNow = true, checks = 3),
            Attempt("old-period", Target(Operation.Claim), origin = "1.2.1", state = ResultState.Unverifiable, archived = true),
            Attempt("move", move, digest = moveDigest("move", 4, "第四类"), state = ResultState.Checking, origin = "1.2.1")),
        historyOfActions = listOf(
            Attempt("new-edit", edit, origin = "1.2.1", state = ResultState.Completed, submittedAt = 3, checkedAt = 4),
            Attempt("old-edit", edit, a, origin = "1.2.1", state = ResultState.Partial,
                digest = a.intentDigest(Extras(), "old-edit"), submittedAt = 1, checkedAt = 2),
            Attempt("proof", reply.target, origin = "1.2.1", state = ResultState.Completed, evidenceId = "1/44"),
            Attempt("paid", Target(Operation.Buy, topic = topic.ref, post = PostId.Original, floor = 0), price = 10,
                paid = true, origin = "1.2.1", state = ResultState.Refresh))'''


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
        template = SOURCE
        if variant == 'v223':
            template = template.replace('    val data =', ROUND3 + '    val data =')
            template = template.replace('import app.kf.data.*', 'import app.kf.data.*\nimport app.kf.site.ReadLimits')
            rows = ROUND3_ROWS
        (src / 'Seed.kt').write_text(template.replace('SEED_ROWS', rows), encoding='utf8')
        init = root / 'seed.gradle'
        target = 'v6' if variant == 'v223' else variant
        init.write_text((ROOT / 'tools/upgrade-seed.init.gradle').read_text(encoding='utf8').replace("'v4'", repr(target)), encoding='utf8')
        gradle = [str(root / 'gradlew.bat')] if os.name == 'nt' else ['sh', 'gradlew']
        subprocess.run(gradle + ['-I', str(init), '-PkfBenchmark=' + target, '--max-workers=2',
                                ':benchApp:assembleBenchmark'], cwd=root, check=True)
        shutil.copyfile(root / 'benchApp/build/outputs/apk/benchmark/benchApp-benchmark-unsigned.apk', output / (variant + '.apk'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--round3', action='store_true', help='Build only the 223 migration fixture')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.round3:
        build(args.out.resolve(), 'e75428a441256b2471bb710bc7d62cc988bacfa5', 'v223')
    else:
        build(args.out.resolve(), '1b07d0742e3b4ed4ce96a855876b94fe09da5133', 'v5')
        build(args.out.resolve(), 'c702478c0dcac91ac5ad78fce9304ecf6b08f050', 'v6')
