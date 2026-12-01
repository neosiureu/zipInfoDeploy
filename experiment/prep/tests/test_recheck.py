# -*- coding: utf-8 -*-
"""순서 12: 검사기 v3의 세 코드(score.report_codes), 실제 답 대조(prep recheck), 검사기 v3 기록 읽기, 정한 차례(stats 판단).

- 같은 예문 묶음 data/rules_v3.json의 want는 파이썬이 그 글로 낸 값이다. 자바 RulesV3Test가 같은 묶음을 Checker.reportCodes로 본다.
- 검사기 v3 기록은 data/score_fx_v1(검사기 v1)의 설정·plan.txt·기록 머리의 version을 v3로 바꿔 흉내 낸다(test_score_v3.Exp3처럼).
- 실제 답 대조의 자바 쪽 파일(recheck/java.tsv)은 여기서는 파이썬 셈으로 지어 댐 자체를 본다. 자바와 파이썬이 같은지는 RulesV3Test와
  PC에서 11c·11d 기록에 거는 recheck가 본다.
"""
import contextlib
import io
import json
import os
import unittest
from fractions import Fraction

from prep import numerals, recheck, score, stats
from prep.tests import test_score_v3 as v3t

HERE = os.path.dirname(os.path.abspath(__file__))
SET = os.path.join(HERE, "data", "rules_v3.json")
K10_V1 = os.path.join(score.CODE_ROOT, "cards", "v1", "K10.md")


def load_set():
    with open(SET, encoding="utf-8") as f:
        return json.load(f)


class TestRulesV3(unittest.TestCase):
    def test_every_case_is_what_python_gives(self):
        doc = load_set()
        cfg = score.load_config(score.CONFIG_V3)
        forbidden = score.forbidden_words(K10_V1)
        for c in doc["cases"]:
            self.assertEqual(c["want"], score.report_codes(c["input"], forbidden, cfg, numerals.PLACEHOLDERS[6])[0], c["name"])
        names = [c["name"] for c in doc["cases"]]
        self.assertEqual((670, 670), (len(names), len(set(names))))
        self.assertEqual({"FORBIDDEN", "LITERAL_DIRECTION", "SOURCE"}, {x for c in doc["cases"] for x in c["want"]})

    def test_python_whitespace_is_the_set_in_the_file(self):
        got = [c for c in range(0x110000) if chr(c).isspace()]
        self.assertEqual(load_set()["python_space"], got)
        self.assertEqual(got, [c for c in range(0x110000) if score.SPACES.fullmatch(chr(c))], "re의 \\s도 같은 29자다")
        self.assertEqual(got, [c for c in range(0x110000) if ("a" + chr(c) + "b").split() == ["a", "b"]], "str.split()도 같은 29자다")
        self.assertEqual(29, len(got))

    def test_the_card_words_and_the_split_examples(self):
        forbidden = score.forbidden_words(K10_V1)
        self.assertEqual(13, len(forbidden))
        self.assertEqual(3, sum(" " in w for w in forbidden))
        self.assertEqual(forbidden, score.forbidden_words(os.path.join(score.CODE_ROOT, "cards", "v0", "K10.md")))
        cfg = score.load_config(score.CONFIG_V3)
        ph = numerals.PLACEHOLDERS[6]
        codes = lambda t, **kw: score.report_codes(dict({"text": t, "value_claims": [], "context_claims": []}, **kw), forbidden, cfg, ph)[0]
        # 끊긴 방향 말은 앞뒤 글자에 매인다(상대 11/30): 뒤가 '다.'면 '싸다', 앞이 '비'면 '비싸'로 걸린다
        self.assertEqual([], codes("비{차이.방향}싸"))
        self.assertEqual(["LITERAL_DIRECTION"], codes("비{차이.방향}싸다."))
        self.assertEqual(["LITERAL_DIRECTION"], codes("비싸{차이.방향}다."))
        self.assertEqual(["LITERAL_DIRECTION"], codes("비{이름}쌉"))
        # 쓰지 않는 말: 본문은 자리표시자를 비운 뒤 붙이고, context는 원문을 붙인다
        self.assertEqual(["FORBIDDEN"], codes("이것은 추{이름}천 입니다"))
        self.assertEqual([], codes("기준값 {가}입니다.", context_claims=[{"text": "추{이름}천", "evidence": "S1.표본수"}]))
        self.assertEqual(["FORBIDDEN"], codes("값이 오를 것입니다"))


class Exp4(v3t.Exp3):
    """검사기 v1 기록(score_fx_v1)의 설정·plan.txt·기록 머리 version을 v3로 바꾼 임시 폴더(검사기 v3 기록 흉내)."""

    def as_checker_v3(self):
        with open(self.settings, encoding="utf-8") as f:
            s = json.load(f)
        s["version"] = "v3"
        with open(self.settings, "w", encoding="utf-8", newline="\n") as f:
            json.dump(s, f, ensure_ascii=False)
        self.edit_text("harness/runs/pilot/plan.txt", "설정 v1", "설정 v3")
        for name in sorted(os.listdir(self.stage())):
            if name.endswith(".jsonl"):
                self.edit_record(name[:-len(".jsonl")], lambda lines: lines[0].update(settings_version="v3"))


class TestCheckerV3Records(unittest.TestCase):
    def setUp(self):
        self.x = Exp4()
        self.x.as_checker_v3()

    def tearDown(self):
        self.x.close()

    def test_versions(self):
        self.assertEqual(("v2", "v3", "v3"), (score.checker_of("v2"), score.checker_of("v3"), score.checker_of("v4")))
        self.assertEqual(score.CONFIG_V3, score.default_config("v3"))

    def test_records_are_scored_and_diffed(self):
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual(0, code, out)
        line = next(o for o in out if o.startswith("글 검사 v2"))
        self.assertIn("기록 대조(검사기 v3)가 다른 제출 0(", line)
        self.assertIn("DIRECTION_PLACE 0·FORBIDDEN 0·LITERAL_DIRECTION 0·SOURCE 0)", line)
        metrics = self.x.read("score/metrics.tsv").decode("utf-8")
        for c in score.REPORT_CODES:
            self.assertIn(f"기록 대조가 다른 제출 {c}", metrics)

    def first_submitted(self):
        rows = [r for r in self.x.results() if r["outcome"] == "SUBMITTED"]
        return rows[0]["run_id"]

    def test_recorded_report_codes_are_diffed_not_scored(self):
        _, _ = self.x.run(config=self.x.config_v3)
        base_rows = {r["run_id"]: r for r in self.x.results()}
        rid = self.first_submitted()
        with open(self.x.stage(rid + ".jsonl"), encoding="utf-8") as f:
            lines = [json.loads(x) for x in f if x.strip()]
        sub = next(e for e in reversed([e for e in lines if e.get("type") in ("submit", "accepted")]) if e.get("type") == "submit")
        text = sub["input"]["text"]
        # 기록에 SOURCE가 있지만 채점 셈에는 없다: 대조에 SOURCE가 나고, CHECKER:SOURCE는 생기지 않는다(채점은 기록의 셋을 버린다)
        self.x.edit_submission(rid, findings=list(sub["findings"]) + ["value_claims[0] SOURCE"])
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        r = {x["run_id"]: x for x in self.x.results()}[rid]
        self.assertEqual(["SOURCE"], r["text_check"]["record_diff"])
        self.assertNotIn("CHECKER:SOURCE", r["codes"])
        self.assertEqual(base_rows[rid]["full"], r["full"])
        # 글에 쓰지 않는 말이 있고 기록에도 FORBIDDEN이 있다: 대조는 같고, 답 전체 코드로 실패한다
        self.x.edit_submission(rid, text=text + " 투자", findings=list(sub["findings"]) + ["text FORBIDDEN"])
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        r = {x["run_id"]: x for x in self.x.results()}[rid]
        self.assertEqual([], r["text_check"]["record_diff"])
        self.assertIn("FORBIDDEN", r["codes"])
        self.assertNotIn("CHECKER:FORBIDDEN", r["codes"])
        self.assertFalse(r["full"])
        # 기록에 없으면 대조에 난다. 둘을 내면(자바는 코드마다 하나) 그것도 난다
        self.x.edit_submission(rid, findings=list(sub["findings"]))
        self.x.run(config=self.x.config_v3)
        self.assertEqual(["FORBIDDEN"], {x["run_id"]: x for x in self.x.results()}[rid]["text_check"]["record_diff"])
        self.x.edit_submission(rid, findings=list(sub["findings"]) + ["text FORBIDDEN", "context_claims[0] FORBIDDEN"])
        self.x.run(config=self.x.config_v3)
        self.assertEqual(["FORBIDDEN"], {x["run_id"]: x for x in self.x.results()}[rid]["text_check"]["record_diff"])

    def test_older_records_ignore_the_three_in_the_diff(self):
        """검사기 v2 기록의 대조에는 셋이 없다(11d 다시 채점이 바이트까지 같아야 한다)."""
        t = {"numerals": 0, "periods": [], "form": False, "after": {}}
        self.assertEqual([], score.record_diff(["text SOURCE"], t, [], "v2", ()))
        self.assertEqual(["SOURCE"], score.record_diff(["SOURCE"], t, [], "v3", ()))
        self.assertEqual([], score.record_diff(["SOURCE"], t, [], "v3", ("SOURCE",)))


class TestRecheck(unittest.TestCase):
    def setUp(self):
        self.x = v3t.Exp3()
        self.x.as_checker_v2()

    def tearDown(self):
        self.x.close()

    def run_recheck(self, expect=None):
        out = []
        code = recheck.run(self.x.settings, exp=self.x.root, expect=expect, out=out.append)
        return code, out

    def write_java(self, edit=None):
        rows, _ = recheck.python_rows(self.x.stage(), score.forbidden_words(self.x.p("cards/v0/K10.md")), score.load_config(score.CONFIG_V3),
                                      numerals.PLACEHOLDERS[6])
        if edit:
            edit(rows)
        os.makedirs(self.x.stage("recheck"), exist_ok=True)
        with open(self.x.stage("recheck/java.tsv"), "w", encoding="utf-8", newline="\n") as f:
            f.write(recheck.HEAD + "\n" + "".join(f"{r}\t{k}\t" + "\t".join(map(str, v)) + "\n" for (r, k), v in sorted(rows.items())))
        return rows

    def test_same_rows_match_and_accepted_is_the_scoring_one(self):
        rows = self.write_java()
        code, out = self.run_recheck()
        self.assertEqual(0, code, out)
        self.assertIn("어긋남 0개", out[-1])
        for name in sorted(os.listdir(self.x.stage())):
            if not name.endswith(".jsonl"):
                continue
            lines = self.x.lines(name)
            sub = score.accepted_submission(lines)
            subs = [e for e in lines if e.get("type") == "submit"]
            acc = [k for (r, k), v in rows.items() if r == name[:-6] and v[-1]]
            self.assertEqual([] if sub is None else [subs.index(sub) + 1], acc, name)

    def test_a_difference_stops_with_ids_only(self):
        def flip(rows):
            k = sorted(rows)[0]
            rows[k][0] = 1 - rows[k][0]
        self.write_java(flip)
        code, out = self.run_recheck()
        self.assertEqual(3, code)
        self.assertTrue(any(o.startswith("코드가 다른 제출 1개: ") for o in out), out)
        self.assertIn("어긋남 1개. 커밋하지 않고 본시험도 돌리지 않는다", out[-1])

    def test_missing_and_extra_rows(self):
        def drop(rows):
            rows.pop(sorted(rows)[0])
            rows[("c99-q999-r1", 1)] = [0, 0, 0, 0]
        self.write_java(drop)
        code, out = self.run_recheck()
        self.assertEqual(3, code)
        self.assertTrue(any(o.startswith("파이썬에만 있는 제출 1개") for o in out))
        self.assertTrue(any(o.startswith("자바에만 있는 제출 1개: c99-q999-r1#1") for o in out))

    def test_expected_counts(self):
        rows = self.write_java()
        acc = [v for v in rows.values() if v[-1]]
        want = ",".join(f"{c}={sum(v[i] for v in acc)}" for i, c in enumerate(score.REPORT_CODES))
        self.assertEqual(0, self.run_recheck(want)[0])
        code, out = self.run_recheck("FORBIDDEN=9,LITERAL_DIRECTION=0,SOURCE=0")
        self.assertEqual(3, code)
        self.assertTrue(out[-1].endswith("— 다름"))
        self.assertEqual(2, self.run_recheck("FORBIDDEN=1")[0])

    def test_no_java_file_or_v0_records_stop(self):
        code, out = self.run_recheck()
        self.assertEqual(2, code)
        self.assertIn("하네스 recheck의 결과가 없다", out[-1])
        y = v3t.base.Exp()
        try:
            out = []
            self.assertEqual(2, recheck.run(y.settings, exp=y.root, out=out.append))
            self.assertIn("검사기 v0 기록", out[-1])
        finally:
            y.close()

    def test_the_cli_runs_it(self):
        from prep import cli
        self.write_java()
        here = os.getcwd()
        screen = io.StringIO()
        try:
            os.chdir(self.x.root)
            with contextlib.redirect_stdout(screen):
                self.assertEqual(0, cli.main(["recheck", os.path.relpath(self.x.settings, self.x.root)]))
        finally:
            os.chdir(here)
        self.assertIn("어긋남 0개", screen.getvalue())


def decision_config(**kw):
    cfg = v3t.v3_config(**kw)
    cfg["comparisons"] = {"main": ["c06", "c01"], "aux": [["c07", "c06"], ["c07", "c01"], ["c04", "c01"]]}
    cfg["decision"] = {"first": ["c06", "c01"], "noninferior": ["c07", "c06"], "delta_pp": 6, "sensitivity": ["c07", "c01"]}
    return cfg


class TestDecision(unittest.TestCase):
    def test_the_main_config(self):
        c = score.load_config(os.path.join(score.CODE_ROOT, "prep", "score_v3_main.json"))
        self.assertEqual({"first": ("c11", "c02"), "noninferior": ("c12", "c11"), "delta_pp": 6, "sensitivity": ("c12", "c02")}, c["decision"])
        self.assertEqual({"main": ("c11", "c02"), "aux": [("c12", "c11"), ("c12", "c02"), ("c09", "c02")]}, c["comparisons"])
        p3 = score.load_config(os.path.join(score.CODE_ROOT, "prep", "score_v3_pilot3.json"))
        self.assertEqual({k: v for k, v in p3.items() if k not in ("comparisons", "decision")},
                         {k: v for k, v in c.items() if k not in ("comparisons", "decision")}, "본시험 설정은 비교와 판단만 다르다")
        self.assertIsNone(p3["decision"])

    def test_bad_decisions_stop(self):
        x = v3t.Exp3()
        try:
            for bad in ({"first": ["c04", "c01"]}, {"noninferior": ["c06", "c07"]}, {"sensitivity": ["c04", "c01"]}, {"delta_pp": 0},
                        {"delta_pp": "6"}, {"extra": 1}):
                cfg = decision_config()
                cfg["decision"].update(bad)
                path = x.p("prep/bad_decision.json")
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    json.dump(cfg, f, ensure_ascii=False)
                code, out = x.run(config=path)
                self.assertEqual(2, code, bad)
                self.assertIn("decision", out[-1], bad)
        finally:
            x.close()

    def verdicts(self, lo1, hi2, lo3):
        D = {"decision": {"first": ("c11", "c02"), "noninferior": ("c12", "c11"), "delta_pp": 6, "sensitivity": ("c12", "c02")}}
        res = {("비교", "c11-c02", "완전 정답", "전체"): (150, Fraction(8, 100), lo1, Fraction(15, 100), 0),
               ("비교", "c12-c11", "완전 정답", "전체"): (150, Fraction(1, 100), Fraction(-2, 100), hi2, 0),
               ("비교", "c12-c02", "완전 정답", "전체"): (150, Fraction(10, 100), lo3, Fraction(15, 100), 0)}
        vinfo = {v: {"name": v} for v in ("c02", "c11", "c12")}
        mm = {("c12", "완전 정답 한 건당 캐시 있음($)"): ("9.3", "150"), ("c11", "완전 정답 한 건당 캐시 있음($)"): ("0.45", "150")}
        return stats.decision_lines(D, res, mm, vinfo)

    def test_the_fixed_order(self):
        lines, screen = self.verdicts(Fraction(2, 100), Fraction(53, 1000), Fraction(4, 100))
        self.assertIn("- 판단: 비열등이다. c11은 c12보다 6%p 넘게 못하지 않다.", lines)
        self.assertIn("- 보존 비 (c11 − c02)/(c12 − c02): 0.80(점 추정값, 기술만)", lines)
        self.assertIn("- 완전 정답 한 건당 캐시 있음 비용 c12/c11: 20.7배(기술만)", lines)
        self.assertEqual("판단(정한 차례): ① c11 − c02 아래 끝 2.0 > 0 넘음 · ② c12 − c11 위 끝 5.3 < 6 넘음, 감도 c12 − c02 아래 끝 4.0 > 0 넘음 → "
                         "비열등이다. c11은 c12보다 6%p 넘게 못하지 않다", screen)
        self.assertIn("①에서 멈춘다", self.verdicts(Fraction(0), Fraction(5, 100), Fraction(4, 100))[1])
        self.assertIn("감도 조건에서 멈춘다", self.verdicts(Fraction(2, 100), Fraction(5, 100), Fraction(0))[1])
        self.assertIn("6%p 안이라고 말할 수 없다", self.verdicts(Fraction(2, 100), Fraction(6, 100), Fraction(4, 100))[1], "위 끝이 꼭 6이면 넘지 못한다")
        self.assertIn("낼 수 없다", self.verdicts(None, Fraction(5, 100), Fraction(4, 100))[1])

    def test_scoring_writes_the_decision_and_keeps_stats_tsv(self):
        x = v3t.Exp3()
        try:
            plain = x.p("prep/plain.json")
            with open(plain, "w", encoding="utf-8", newline="\n") as f:
                json.dump({k: v for k, v in decision_config().items() if k != "decision"}, f, ensure_ascii=False)
            self.assertEqual(0, x.run(config=plain)[0])
            before = x.read("score/stats.tsv")
            report_before = x.read("score/report.md").decode("utf-8")
            path = x.p("prep/decision.json")
            with open(path, "w", encoding="utf-8", newline="\n") as f:
                json.dump(decision_config(), f, ensure_ascii=False)
            code, out = x.run(config=path)
            self.assertEqual(0, code, out)
            self.assertEqual(before, x.read("score/stats.tsv"), "판단은 stats.tsv를 바꾸지 않는다")
            report = x.read("score/report.md").decode("utf-8")
            self.assertNotIn("정한 차례로 읽기", report_before)
            self.assertIn("### 정한 차례로 읽기 (관문 3, prereg_score 8절)", report)
            self.assertIn("방향 자리 뒤 말이 갈래 표에 없으면(DIRECTION_PLACE) 셋 모두 실패다.", report)
            self.assertTrue(any(o.startswith("판단(정한 차례): ① c06 − c01 아래 끝 ") for o in "\n".join(out).split("\n")), out)
        finally:
            x.close()


if __name__ == "__main__":
    unittest.main()
