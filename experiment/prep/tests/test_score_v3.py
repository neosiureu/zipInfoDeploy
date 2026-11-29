# -*- coding: utf-8 -*-
"""순서 11d 채점 v3(규칙 v3 = 규칙 v2 + 글 검사 v2)과 검사기 v2 기록 읽기.

- 글 검사 v2(numerals ver=2): 잠정 두 달 말을 받고(PERIOD_WORD), 방향 자리 바로 뒤 말이 갈래 표에 없으면 DIRECTION_PLACE다. 둘 다 원래 글에서 다시 센다.
- 하네스 설정 version v2의 기록은 검사기 v2다(checker_of). 기록 대조는 기록의 검사기 판으로 센다: 검사기 v1 기록(11c)을 채점 v3으로 다시 매기면
  v1 셈과 대고, 검사기 v2 기록은 v2 셈과 DIRECTION_PLACE의 수까지 댄다. 규칙 v1·v2는 기록의 DIRECTION_PLACE를 보지 않는다.
- 실제 꼴의 기록은 data/score_fx_v1(검사기 v1)을 쓰고, 검사기 v2 기록은 그 설정·plan.txt·기록 머리의 version을 v2로 바꿔 흉내 낸다.
"""
import json
import os
import unittest

from prep import score
from prep.tests import test_score as base
from prep.tests import test_score_v2 as v2t


def v3_config(**kw):
    """시험용 채점 v3 설정: score_v3.json에서 뽑기 수를 줄이고 비교를 시험 자료의 판으로, 같은 실수 표와 판정 표본 빼기를 비운다."""
    with open(score.CONFIG_V3, encoding="utf-8") as f:
        cfg = json.load(f)
    cfg["bootstrap"]["draws"] = base.DRAWS
    cfg["comparisons"] = {"main": ["c06", "c01"], "aux": [["c04", "c01"], ["c05", "c01"], ["c07", "c01"]]}
    cfg["judge_sample_exclude"] = {}
    cfg["mistakes"] = None
    cfg.update(kw)
    return cfg


class Exp3(v2t.Exp1):
    """검사기 v1 기록(score_fx_v1)을 꾸린 임시 폴더에 채점 v3 설정을 더한다."""

    def __init__(self):
        super().__init__()
        self.config_v3 = self.p("prep/score_test_v3.json")
        with open(self.config_v3, "w", encoding="utf-8", newline="\n") as f:
            json.dump(v3_config(), f, ensure_ascii=False)

    def as_checker_v2(self):
        """설정 version, plan.txt 머리, 기록 머리의 settings_version을 v2로 바꾼다(검사기 v2 기록 흉내). 판정 줄은 고친 기록의 해시로 다시 묶는다."""
        with open(self.settings, encoding="utf-8") as f:
            s = json.load(f)
        s["version"] = "v2"
        with open(self.settings, "w", encoding="utf-8", newline="\n") as f:
            json.dump(s, f, ensure_ascii=False)
        self.edit_text("harness/runs/pilot/plan.txt", "설정 v1", "설정 v2")
        for name in sorted(os.listdir(self.stage())):
            if name.endswith(".jsonl"):
                self.edit_record(name[:-len(".jsonl")], lambda lines: lines[0].update(settings_version="v2"))

    def edit_submission(self, rid, text=None, findings=None):
        """받아들여진 제출의 원래 글과 findings를 고친다(그린 글은 그대로)."""
        def fn(lines):
            last = None
            for e in lines:
                if e.get("type") == "submit":
                    last = e
                elif e.get("type") == "accepted":
                    break
            if text is not None:
                last["input"]["text"] = text
            if findings is not None:
                last["findings"] = list(findings)
        self.edit_record(rid, fn)


class TestFixtureV3(unittest.TestCase):
    def setUp(self):
        self.x = Exp3()

    def tearDown(self):
        self.x.close()

    def test_checker_v1_records_with_rule_v3(self):
        """11c를 다시 매기는 길: 검사기 v1 기록에 채점 v3. 시험 자료에는 두 달 말·표에 없는 방향 자리 뒤가 없어 실행마다 채점 v2와 같다."""
        self.assertEqual(0, self.x.run()[0])
        two = {r["run_id"]: (r["value"], r["rule"], r["full"], r["codes"]) for r in self.x.results()}
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual(0, code, out)
        self.assertIn("완전 정답 v3(판정 넣음)", out[0])
        line = next(l for l in out if l.startswith("글 검사 v2"))
        self.assertIn("기록 대조(검사기 v1)가 다른 제출 0(NUMERAL 0·PERIOD_WORD 0·PLACEHOLDER_FORM 0·TEXT 0)", line)
        self.assertTrue(line.endswith(", DIRECTION_PLACE 0"), line)
        three = {r["run_id"]: (r["value"], r["rule"], r["full"], r["codes"]) for r in self.x.results()}
        self.assertEqual(two, three)
        with open(self.x.stage("score/metrics.tsv"), encoding="utf-8") as f:
            m = f.read()
        self.assertIn("c06\t진단\t기록 대조(검사기 v1)가 다른 제출\t0\t2", m)
        self.assertNotIn("기록 대조가 다른 제출 DIRECTION_PLACE", m)
        with open(self.x.stage("score/report.md"), encoding="utf-8") as f:
            self.assertIn("기간 말과 잠정 두 달 말을 받음", f.read())

    def test_rule_v3_takes_provisional_two_months_on_v1_records(self):
        """검사기 v1은 잠정 두 달 말을 PERIOD_WORD로 적었다. 규칙 v3은 받고(완전 정답), 대조는 v1 셈과 대서 다르지 않다."""
        good = "c01-q001-r1"
        text = next(e for e in self.x.lines(good + ".jsonl") if e.get("type") == "submit")["input"]["text"]
        self.x.edit_submission(good, text=text + " 최근 두 달은 잠정치입니다.", findings=["text PERIOD_WORD"])
        self.assertEqual(0, self.x.run(pin=None)[0])
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], r["codes"], r["text_check"]["record_diff"]), (False, ["CHECKER:PERIOD_WORD"], []))
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], r["full"], r["codes"], r["text_check"]["record_diff"]), (True, True, [], []))
        self.assertEqual([[2, True]], r["text_check"]["periods"])

    def test_checker_v2_records(self):
        """11d의 길: 설정 version v2 → 검사기 v2. 대조에 DIRECTION_PLACE가 들고, 기록의 DIRECTION_PLACE는 다시 센 것과 댄다."""
        self.x.as_checker_v2()
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual(0, code, out)
        line = next(l for l in out if l.startswith("글 검사 v2"))
        self.assertIn("기록 대조(검사기 v2)가 다른 제출 0(NUMERAL 0·PERIOD_WORD 0·PLACEHOLDER_FORM 0·TEXT 0·DIRECTION_PLACE 0)", line)
        good = "c01-q001-r1"
        text = next(e for e in self.x.lines(good + ".jsonl") if e.get("type") == "submit")["input"]["text"]
        self.assertTrue(text.endswith(".방향}."), "시험 자료의 글은 방향 자리로 끝난다")
        self.x.edit_submission(good, text=text[:-1] + " 다만 표본이 적습니다.", findings=["text DIRECTION_PLACE"])
        code, out = self.x.run(config=self.x.config_v3, pin=None)
        self.assertEqual(0, code, out)
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], r["full"], r["full_all_numerals"], r["full_no_numeral"]), (False, False, False, False))
        self.assertEqual((["CHECKER:DIRECTION_PLACE"], []), (r["codes"], r["text_check"]["record_diff"]))
        self.assertIn(", DIRECTION_PLACE 1", next(l for l in out if l.startswith("글 검사 v2")))
        with open(self.x.stage("score/metrics.tsv"), encoding="utf-8") as f:
            m = f.read()
        self.assertIn("c01\t진단\t기록 대조(검사기 v2)가 다른 제출\t0\t1", m)
        self.assertIn("c01\t진단\t기록 대조가 다른 제출 DIRECTION_PLACE\t0\t1", m)
        self.assertIn("c01\t진단\t글 방향 자리 뒤 표에 없음\t1\t1", m)
        # 기록에 없으면 대조가 잡는다. 규칙 v2는 DIRECTION_PLACE를 보지 않는다(대조는 기록의 검사기 판 v2로 센다).
        self.x.edit_submission(good, findings=[])
        self.assertEqual(0, self.x.run(config=self.x.config_v3, pin=None)[0])
        self.assertEqual(["DIRECTION_PLACE"], v2t.by_id(self.x.results())[good]["text_check"]["record_diff"])
        self.x.edit_submission(good, findings=["text DIRECTION_PLACE"])
        self.assertEqual(0, self.x.run(pin=None)[0])
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], r["full"], r["text_check"]["record_diff"]), (True, True, []))


class TestVersionsV3(unittest.TestCase):
    def test_checker_and_default_config(self):
        self.assertEqual(("v2", "v2"), (score.checker_of("v2"), score.checker_of("v3")))
        self.assertEqual(score.CONFIG_V3, score.default_config("v2"))
        v2 = score.load_config(score.CONFIG_V2)
        v3 = score.load_config(score.CONFIG_V3)
        self.assertEqual("v3", v3["version"])
        self.assertEqual({k: v for k, v in v2.items() if k != "version"}, {k: v for k, v in v3.items() if k != "version"},
                         "v3 설정은 version만 다르다")
        p3 = score.load_config(score.CONFIG_V3.replace("score_v3.json", "score_v3_pilot3.json"))
        self.assertEqual({"main": ("c11", "c02"), "aux": [("c12", "c11"), ("c12", "c02")]}, p3["comparisons"])
        self.assertEqual({k: v for k, v in v3.items() if k != "comparisons"}, {k: v for k, v in p3.items() if k != "comparisons"},
                         "11d 설정은 비교만 다르다")

    def test_v3_on_checker_v0_records_stops(self):
        x = base.Exp()
        try:
            path = x.p("prep/score_test_v3.json")
            with open(path, "w", encoding="utf-8", newline="\n") as f:
                json.dump(v3_config(), f, ensure_ascii=False)
            code, out = x.run(config=path)
            self.assertEqual(2, code)
            self.assertIn("채점 v3는 검사기 v1 기록", out[-1])
        finally:
            x.close()


# ---------------------------------------------------------------- 실행 하나

CFG3_1 = dict(score.load_config(score.CONFIG_V3), checker="v1", placeholder=6, latin={})
CFG3_2 = dict(score.load_config(score.CONFIG_V3), checker="v2", placeholder=6, latin={})
CFG2_2 = dict(score.load_config(score.CONFIG_V2), checker="v2", placeholder=6, latin={})
TWO = base.TEXT + " 최근 두 달은 잠정치입니다."
NEXT = "같은 법정동 실거래 기준값보다 {가} {가.방향} 다만 표본이 적습니다."


def run1(text, cfg, findings=()):
    return v2t.run1(v2t.v1_record(text=text, findings=findings), cfg)


class TestPiecesV3(unittest.TestCase):
    def test_provisional_two_months(self):
        r = run1(TWO, v2t.CFG2, ["text PERIOD_WORD"])
        self.assertEqual((r["rule"], r["codes"], r["text_check"]["record_diff"]), (False, ["CHECKER:PERIOD_WORD"], []))
        r = run1(TWO, CFG3_1, ["text PERIOD_WORD"])
        self.assertEqual((r["full"], r["codes"], r["text_check"]["record_diff"]), (True, [], []), "검사기 v1 기록은 v1 셈과 댄다")
        r = run1(TWO, CFG3_2)
        self.assertEqual((r["full"], r["text_check"]["record_diff"]), (True, []))
        r = run1(TWO, CFG3_2, ["text PERIOD_WORD"])
        self.assertEqual(["PERIOD_WORD"], r["text_check"]["record_diff"], "검사기 v2는 잠정 두 달 말을 적지 않는다")
        r = run1(base.TEXT + " 최근 두 달 거래입니다. 잠정치입니다.", CFG3_2, ["text PERIOD_WORD"])
        self.assertEqual((r["rule"], r["codes"], r["text_check"]["record_diff"]), (False, ["CHECKER:PERIOD_WORD"], []), "잠정이 다른 문장")
        r = run1(base.TEXT + " 최근 석 달은 잠정치입니다.", CFG3_2, ["text PERIOD_WORD"])
        self.assertEqual((r["rule"], r["codes"]), (False, ["CHECKER:PERIOD_WORD"]), "두 달만 받는다")
        r = run1(TWO, CFG3_2)
        self.assertEqual((r["full_all_numerals"], r["full_no_numeral"]), (False, True), "(가)는 기간 말을 그대로 실패로 세고, (나)는 수사를 모두 뺀다")

    def test_direction_place(self):
        r = run1(NEXT, v2t.CFG2)
        self.assertEqual((r["full"], r["text_check"]["after"]), (True, {"표에 없음": 1}), "규칙 v2는 보지 않는다")
        r = run1(NEXT, CFG3_1)
        self.assertEqual((r["rule"], r["codes"], r["text_check"]["record_diff"]), (False, ["CHECKER:DIRECTION_PLACE"], []))
        self.assertEqual((r["full_all_numerals"], r["full_no_numeral"]), (False, False), "셋 모두 떨어진다")
        r = run1(NEXT, CFG3_2, ["text DIRECTION_PLACE"])
        self.assertEqual((r["codes"], r["text_check"]["record_diff"]), (["CHECKER:DIRECTION_PLACE"], []))
        r = run1(NEXT, CFG3_2)
        self.assertEqual(["DIRECTION_PLACE"], r["text_check"]["record_diff"])
        r = run1(NEXT, CFG2_2, ["text DIRECTION_PLACE"])
        self.assertEqual((r["full"], r["text_check"]["record_diff"]), (True, []), "규칙 v2는 기록의 DIRECTION_PLACE를 버린다")
        r = run1("같은 법정동 실거래 기준값보다 {가} {가.방향} {가.방향} 다만 표본이 적습니다.", CFG3_2, ["text DIRECTION_PLACE"])
        self.assertEqual(["DIRECTION_PLACE"], r["text_check"]["record_diff"], "방향 자리마다 하나씩 댄다")

    def test_a_space_before_the_mark_is_an_end_in_v3(self):
        text = "같은 법정동 실거래 기준값보다 {가} {가.방향} ."
        r = run1(text, CFG3_2)
        self.assertEqual((r["full"], r["text_check"]["after"]), (True, {"문장부호·끝": 1}))
        r = run1(text, v2t.CFG2)
        self.assertEqual((r["full"], r["text_check"]["after"]), (True, {"표에 없음": 1}), "v1 셈은 그대로다")

    def test_sound_submission_uses_rule_v3(self):
        for text, want in ((TWO, True), (NEXT, False)):
            ev = v2t.v1_record(text=text)
            sub = next(e for e in ev if e["type"] == "submit")
            self.assertEqual(want, score.sound_submission(sub, ev, base.answer(), base.FORBIDDEN, CFG3_2), text)


if __name__ == "__main__":
    unittest.main()
