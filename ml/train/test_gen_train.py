"""gen_train.py 점검: 평가 세트와 겹치지 않는지, 정답이 자기 판정을 통과하는지.

사용: python -I ml/train/test_gen_train.py
"""
import json
import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).parent
EVAL = HERE.parent / "eval"
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(EVAL))
import gen_train as T  # noqa: E402

EVAL_FILES = ["cases.json", "cases_generated.json", "cases_holdout.json", "cases_fresh.json", "fewshot.json"]
VARIANTS = 3


def eval_items():
    return [c for f in EVAL_FILES for c in json.loads((EVAL / f).read_text(encoding="utf-8"))]


def normalize(sql):
    """숫자와 문자열 리터럴을 ?로 바꿔 공백·대소문자를 맞춘다."""
    sql = re.sub(r"'[^']*'", "?", sql)
    sql = re.sub(r"\b\d+\b", "?", sql)
    return re.sub(r"\s+", " ", sql).strip().lower()


def table_names(items):
    return {m.lower() for c in items for m in re.findall(r"CREATE TABLE (\w+)", c["schema"])}


class GenTrainTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.cases = T.generate(VARIANTS)

    def test_kinds_are_at_least_twenty_and_not_eval_kinds(self):
        kinds = {c["kind"] for c in self.cases}
        eval_kinds = {c["kind"].removeprefix("h-").removeprefix("n-") for c in eval_items() if "kind" in c}
        self.assertGreaterEqual(len(kinds), 20)
        self.assertEqual(kinds & eval_kinds, set())

    def test_tables_do_not_overlap_with_eval_or_fewshot(self):
        self.assertEqual(table_names(self.cases) & table_names(eval_items()), set())

    def test_normalized_queries_do_not_overlap_with_eval(self):
        eval_queries = {normalize(c["query"]) for c in eval_items()}
        self.assertEqual({normalize(c["query"]) for c in self.cases} & eval_queries, set())

    def test_ids_are_unique(self):
        ids = [c["id"] for c in self.cases]
        self.assertEqual(len(ids), len(set(ids)))

    def test_every_gold_answer_passes_guard_and_judge(self):
        for c in self.cases:
            T.validate(c)

    def test_output_is_deterministic(self):
        again = T.generate(VARIANTS)
        self.assertEqual([T.to_line(c) for c in self.cases], [T.to_line(c) for c in again])

    def test_line_has_system_user_assistant_with_valid_json_answer(self):
        row = json.loads(T.to_line(self.cases[0]))
        self.assertEqual([m["role"] for m in row["messages"]], ["system", "user", "assistant"])
        answer = json.loads(row["messages"][2]["content"])
        self.assertEqual(set(answer), {"type", "statement", "rationale", "expected_improvement", "evidence"})

    def test_all_three_answer_types_are_present(self):
        self.assertEqual({c["answer"]["type"] for c in self.cases}, {"INDEX", "REWRITE", "CACHE"})

    def test_judge_rejects_a_wrong_answer(self):
        c = next(c for c in self.cases if c["kind"] == "three-col-composite")
        wrong = dict(c["answer"], statement=f"CREATE INDEX i ON {c['answer']['statement'].split(' ON ')[1].split(' ')[0]} (id)")
        self.assertFalse(T.E.check_correct(c, wrong)[0])


if __name__ == "__main__":
    unittest.main()
