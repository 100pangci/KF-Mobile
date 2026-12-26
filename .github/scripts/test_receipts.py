"""Keep the release evidence table in sync with the production dispatch paths."""
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'shared/src/commonMain/kotlin/app/kf'


class ReceiptTests(unittest.TestCase):
    def test_result_checks_are_not_user_tasks(self):
        for source in (SOURCE / 'ui').glob('*.kt'):
            text = source.read_text(encoding='utf-8')
            for prompt in ('待核对', '项需要决定', '重新核对回复', '查看核验依据', '重新加载本楼',
                           'composer::checkReply', 'composer::checkPurchase', '请刷新背包'):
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
