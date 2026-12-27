"""Keep the release evidence table in sync with the production dispatch paths."""
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'shared/src/commonMain/kotlin/app/kf'


class ReceiptTests(unittest.TestCase):
    def test_offline_redaction_preserves_exact_clauses_without_reconstructing_masks(self):
        from tools.receipt_shape import inspect
        sample = ('<head><meta http-equiv=refresh content="2;url=kf_growup.php"></head>'
                  '<body><center><div>提示信息<br><span>领取成功，请明天再来</span><br>'
                  '<a href="kf_growup.php">如果您的浏览器没有自动跳转,请点击这里</a></div></center></body>')
        self.assertEqual('claim-full', inspect(sample.encode())['clause'])
        for suffix in ('??', '……', '再来，失败', '再来' + ' ' * 151 + '其他', '私密内容'):
            result = inspect(sample.replace('再来', suffix).encode())
            self.assertEqual('unknown', result['clause'])
            self.assertNotIn('私密内容', str(result))
        self.assertEqual('invalid', inspect(b'\xff')['encoding'])
        self.assertEqual('replacement', inspect('�'.encode())['encoding'])
        self.assertTrue(inspect(sample.replace('<span>', '<span hidden>').encode())['blocked'])
        self.assertEqual('unknown', inspect(sample.replace('kf_growup', 'other', 1).encode())['destination'])
        self.assertEqual('counter', inspect(b'<b>123</b>')['shape'])
        self.assertEqual('equip-fragment', inspect('装备完毕<br>请刷新'.encode())['shape'])

    def test_result_checks_are_not_user_tasks(self):
        for source in (SOURCE / 'ui').glob('*.kt'):
            text = source.read_text(encoding='utf-8')
            for prompt in ('待核对', '项需要决定', '重新核对回复', '查看核验依据', '重新加载本楼',
                           'composer::checkReply', 'composer::checkPurchase', '请刷新背包', '另写一篇', '请勿重复购买',
                           '暂时无法确认回复帖子结果', '论坛可能已收到这次操作，请勿重复提交。', '结果会自动更新，可以离开此页。'):
                with self.subTest(file=source.name, prompt=prompt):
                    self.assertFalse(prompt in text)

    def test_evidence_matrix(self):
        enum = (SOURCE / 'domain/Composition.kt').read_text(encoding='utf-8')
        entries = enum.split('enum class Operation', 1)[1].split(';', 1)[0]
        operations = set(re.findall(r'\b(\w+)\s*\("', entries))
        policy = (SOURCE / 'data/Outcomes.kt').read_text(encoding='utf-8')
        direct = set(re.findall(r'Operation\.(\w+)', policy.split('-> Evidence.DirectOnly')[0].split('-> Evidence.Query')[-1]))
        self.assertEqual((31, 15), (len(operations), len(direct)))
        groups = {'直接': direct, '常规': operations - direct,
                  '独立': {'Login', 'AddBookmark', 'RemoveBookmark', 'OpenInboxMessage'},
                  '网页': {'sywp', 'cswp', 'rlzb', '连战'}}
        current = (ROOT / 'docs/v1.2.1/ROUND3.md').read_text(encoding='utf-8')
        details = [line.split('|')[1:-1] for line in current.splitlines() if line.startswith('|') and line.endswith('|')]
        sums = [0, 0, 0]
        for name, expected in groups.items():
            entries = [row for row in details if row[0] == name and len(row) != 4]
            self.assertCountEqual(expected, [row[1] for row in entries])
            for row in entries:
                self.assertEqual(7, len(row))
                self.assertTrue(all(cell.strip() for cell in row))
                self.assertIn(row[3], ('有', '无'))
                self.assertIn(row[4], ('有', '无'))
                self.assertIn(row[6], ('未测', '已测', '跳过'))
            counts = [sum(row[col] == value for row in entries) for col, value in ((3, '有'), (4, '有'), (6, '已测'))]
            self.assertIn([name, *(f'{n}/{len(entries)}' for n in counts)], details)
            if name in ('直接', '常规'):
                sums = [a + b for a, b in zip(sums, counts)]
        self.assertIn(['Operation', *(f'{n}/31' for n in sums)], details)
        doc = (ROOT / 'docs/v1.2.1/ROUND2.md').read_text(encoding='utf-8')
        rows = [line.split('|')[1:-1] for line in doc.splitlines() if line.startswith('|') and line.endswith('|')]
        for name, expected in groups.items():
            entries = [row for row in rows if row[0] == name]
            self.assertCountEqual(expected, [row[1] for row in entries])
            for row in entries:
                self.assertEqual(8, len(row), row)
                self.assertTrue(all(field.strip() for field in row), row)
                self.assertIn(row[2], ('有', '无'))
                self.assertIn(row[3], ('有', '无'))
                self.assertIn(row[4], ('有', '无'))
                if row[2] == '有':
                    self.assertRegex(row[5], r'R2-\d{3}')
            counts = [sum(row[col] == '有' for row in entries) for col in (2, 3, 4)]
            self.assertIn(f'|汇总|{name}|{len(entries)}|{counts[0]}|{counts[1]}|{counts[2]}|', doc)
