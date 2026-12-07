# -*- coding: utf-8 -*-
"""실제 자료 층 5-3(설계 c판): 창 모듈(prep/window.py)과 창을 받는 셈(answers·numerals·score·stats·cli).

- 얼린 창 V1(202311~202610, 잠정 두 달)은 지금 상수와 같은 값을 낸다. 창을 주지 않는 길은 바이트까지 그대로다.
- 창 파일은 한 줄 'YYYYMM~YYYYMM N'이다. N이 없거나 범위 밖이면 받지 않는다.
- v2부터 잠정 세 달: 기간 말의 길이, claim 잠정, report 글이 창의 N을 따른다. 정답은 N에 기대지 않는다.
- 채점 files.data: v2 폴더의 정답과 창을 쓰고, 채점 지문에 data 칸이 붙는다.
"""
import contextlib
import hashlib
import io
import json
import os
import shutil
import tempfile
import unittest
from fractions import Fraction
from types import SimpleNamespace

from prep import answers, cli, score
from prep import numerals as N
from prep import window as W
from prep.tests import test_score_v2 as v2t
from prep.tests import test_score_v3 as v3t

V2 = W.Window("202312", "202611", 3)


class TestWindow(unittest.TestCase):
    def test_v1_is_the_frozen_constants(self):
        self.assertEqual((W.V1.first, W.V1.last, W.V1.prov_months), ("202311", "202610", 2))
        self.assertEqual(W.V1.prov(), (N.PROV_FROM, N.PROV_TO))
        self.assertEqual(W.V1.prov_months, N.PROV_MONTHS)
        self.assertEqual(W.V1.recent(), score.RECENT)
        self.assertEqual(W.V1.recent(), cli.RECENT)
        self.assertEqual((W.V1.history_start(), W.V1.history_end()), ("20231101", "20261031"))
        self.assertEqual(len(W.V1.months()), 36)
        self.assertEqual(W.V1.text(), "202311~202610 2")
        self.assertEqual(W.V1.span(), "202311~202610")

    def test_back_is_the_old_months_back(self):
        def old(n):
            y, m = answers.END
            out = []
            for _ in range(n):
                out.append("%04d%02d" % (y, m))
                m -= 1
                if m == 0:
                    y, m = y - 1, 12
            return sorted(out)
        for n in range(1, 37):
            self.assertEqual(old(n), answers.months_back(n))
            self.assertEqual(old(n), W.V1.back(n))
        for bad in (0, 37, True, "3"):
            with self.assertRaises(W.WindowError):
                W.V1.back(bad)

    def test_a_moved_window(self):
        self.assertEqual(V2.months()[0], "202312")
        self.assertEqual(len(V2.months()), 36)
        self.assertEqual(V2.recent(), ("202512", "202611"))
        self.assertEqual(V2.back(3), ["202609", "202610", "202611"])
        self.assertEqual(answers.months_back(6, V2), ["202606", "202607", "202608", "202609", "202610", "202611"])
        self.assertEqual((V2.history_start(), V2.history_end()), ("20231201", "20261130"))
        self.assertEqual(W.Window("202301", "202402", 1).history_end(), "20240229")

    def test_provisional_months_follow_n(self):
        self.assertEqual(V2.prov(), ("202609", "202611"))
        self.assertEqual(W.Window("202312", "202611", 2).prov(), ("202610", "202611"))
        self.assertEqual(W.Window("202402", "202501", 3).prov(), ("202411", "202501"))
        # 셋째 달(202609)로 끝나는 기간: 두 달이면 잠정이 아니고 세 달이면 잠정이다
        self.assertFalse(W.Window("202312", "202611", 2).provisional("202601", "202609"))
        self.assertTrue(V2.provisional("202601", "202609"))
        # 가운데 달 한 달만 든 기간도 잠정이다
        self.assertTrue(V2.provisional("202610", "202610"))
        self.assertFalse(V2.provisional("202501", "202608"))

    def test_bad_windows(self):
        for args in (("202313", "202611", 3), ("20231", "202611", 3), ("202611", "202312", 3), ("202611", "202611", 2),
                     ("202312", "202611", 0), ("202312", "202611", True), ("202312", "202611", "3"), (202312, "202611", 3)):
            with self.subTest(args=args), self.assertRaises(W.WindowError):
                W.Window(*args)
        with self.assertRaises(TypeError):
            W.Window("202312", "202611")  # 길이는 기본값이 없다

    def test_the_window_file_line(self):
        self.assertEqual(W.parse("202312~202611 3"), V2)
        self.assertEqual(W.parse("  202312~202611 3\r\n"), V2)
        self.assertEqual(W.parse(V2.text() + "\n"), V2)
        for bad in ("202312~202611", "202312~202611 0", "202312~202611 03", "202312~202611 3 3", "202312~202611  3", "202312-202611 3",
                    "202312~202611 37", "202601~202602 3", "202313~202611 3", "202312~202611 3\n202312~202611 3", "", None, "﻿202312~202611 3"):
            with self.subTest(bad=bad), self.assertRaises(W.WindowError):
                W.parse(bad)
        self.assertEqual(W.parse("202312~202611 36").prov(), ("202312", "202611"))

    def test_read_from_a_file(self):
        d = tempfile.mkdtemp()
        try:
            p = os.path.join(d, W.FILE)
            with open(p, "wb") as f:
                f.write(b"202312~202611 3\r\n")
            self.assertEqual(W.read(p), V2)
            with open(p, "wb") as f:
                f.write(b"202312~202611\n")
            with self.assertRaises(W.WindowError) as e:
                W.read(p)
            self.assertIn("window.txt", str(e.exception))
        finally:
            shutil.rmtree(d)

    def test_span_only(self):
        w = W.parse_span("202312~202611")
        self.assertEqual((w.first, w.last), ("202312", "202611"))
        for bad in ("202312~202611 3", "202312~", "202611~202312", None):
            with self.subTest(bad=bad), self.assertRaises(W.WindowError):
                W.parse_span(bad)

    def test_words_for_the_report(self):
        self.assertEqual([W.Window("202301", "202412", n).prov_word() for n in (1, 2, 3, 4, 10, 11, 12)],
                         ["한", "두", "세", "네", "열", "열한", "열두"])
        with self.assertRaises(W.WindowError):
            W.Window("202301", "202412", 13).prov_word()

    def test_data_names(self):
        for ok in ("v2", "v9", "v10", "v123"):
            self.assertEqual(W.data_name(ok), ok)
        for bad in ("v1", "v0", "v01", "2", "V2", "v2/../x", "v2 ", "", None, 2):
            with self.subTest(bad=bad), self.assertRaises(W.WindowError):
                W.data_name(bad)
        self.assertEqual((W.data_dir("v2"), W.data_expected("v2")), ("prep/out/v2", "prep/expected_v2.txt"))

    def test_hash_list(self):
        d = tempfile.mkdtemp()
        try:
            p = os.path.join(d, "expected_v2.txt")
            h = "a" * 64
            with open(p, "w", encoding="utf-8", newline="\r\n") as f:
                f.write(f"# 판 v20261205-030000, 창 202312~202611, 잠정 3달\n\n{h}  window.txt  16\n{'B' * 64}  raw.zip  9\n")
            self.assertEqual(W.read_list(p), {"window.txt": (h.upper(), 16), "raw.zip": ("B" * 64, 9)})
            for bad in (f"{h}  window.txt\n", f"{'g' * 64}  window.txt  16\n", f"{h}  window.txt  x\n", f"{h}  a  1\n{h}  a  1\n"):
                with open(p, "w", encoding="utf-8", newline="\n") as f:
                    f.write(bad)
                with self.subTest(bad=bad), self.assertRaises(W.WindowError):
                    W.read_list(p)
        finally:
            shutil.rmtree(d)


def claim(start, end, prov=True):
    return {"stat_claims": [{"slot": "가", "start_month": start, "end_month": end, "provisional": prov}], "value_claims": []}


class TestNumeralsWindow(unittest.TestCase):
    def test_v1_is_the_default(self):
        inp = claim("202511", "202610")
        t = "최근 두 달은 잠정치입니다."
        self.assertEqual(N.scan(t, inp, 6, 2), N.scan(t, inp, 6, 2, W.V1))
        self.assertEqual(N.scan(t, inp, 6, 2)["periods"], [[2, True]])
        self.assertEqual(N.scan("최근 세 달은 잠정치입니다.", inp, 6, 2)["periods"], [[3, False]])

    def test_three_months_with_n_3(self):
        inp = claim("202512", "202611")
        self.assertEqual(N.scan("최근 세 달은 잠정치입니다.", inp, 6, 2, V2)["periods"], [[3, True]])
        self.assertEqual(N.scan("최근 석 달은 잠정치입니다.", inp, 6, 2, V2)["periods"], [[3, True]])
        self.assertEqual(N.scan("최근 두 달은 잠정치입니다.", inp, 6, 2, V2)["periods"], [[2, False]], "같은 길이의 claim이 없는 두 달은 받지 않는다")
        self.assertEqual(N.scan("최근 세 달 거래입니다. 잠정치입니다.", inp, 6, 2, V2)["periods"], [[3, False]], "잠정이 다른 문장")
        self.assertEqual(N.scan("최근 세 달은 잠정치입니다.", inp, 6, 1, V2)["periods"], [[3, False]], "글 검사 v1은 잠정 기간 말을 받지 않는다")

    def test_the_claim_must_touch_the_provisional_months_of_the_window(self):
        only_third = claim("202601", "202609")
        self.assertTrue(N.prov_claim(only_third, V2))
        self.assertFalse(N.prov_claim(only_third, W.Window("202312", "202611", 2)))
        self.assertEqual(N.scan("최근 세 달은 잠정치입니다.", only_third, 6, 2, V2)["periods"], [[3, True]])
        self.assertFalse(N.prov_claim(claim("202501", "202608"), V2))
        self.assertTrue(N.prov_claim(claim("202610", "202610"), V2), "가운데 달만 든 claim")

    def test_scan_reads_the_provisional_months_from_the_window(self):
        last = claim("202611", "202611")
        self.assertTrue(N.prov_claim(last, V2))
        self.assertFalse(N.prov_claim(last), "V1의 잠정 달(202609~202610)에는 닿지 않는다")
        self.assertEqual(N.scan("최근 세 달은 잠정치입니다.", last, 6, 2, V2)["periods"], [[3, True]], "scan은 창의 잠정 달로 claim을 본다")
        self.assertEqual(N.scan("최근 두 달은 잠정치입니다.", last, 6, 2)["periods"], [[2, False]])


class TestScoreWindow(unittest.TestCase):
    def test_provisional(self):
        self.assertTrue(score.provisional("202511", "202610"))
        self.assertFalse(score.provisional("202501", "202608"))
        self.assertTrue(score.provisional("202601", "202609", V2))
        self.assertFalse(score.provisional("202601", "202609", W.Window("202312", "202611", 2)))
        self.assertEqual(score.provisional("202601", "202610", W.V1), score.provisional("202601", "202610"))

    def test_items_follow_the_window(self):
        a = {"qtype": "T5", "call": {"start_month": "202512", "end_month": "202611", "deal": "매매"}, "scope": "법정동", "sample": 9,
             "basis": "100", "diff": "1.0", "t5_count": 3}
        two = score.items_for(a, W.Window("202312", "202611", 2))
        three = score.items_for(a, V2)
        self.assertEqual([i.fields for i in two], [i.fields for i in three], "정답 기간은 마지막 달로 끝나 N과 상관없이 잠정이다")
        self.assertEqual(three[-1].fields["period"], ("202512", "202611"))
        self.assertEqual(score.items_for(dict(a, call=dict(a["call"], start_month="202511", end_month="202610")))[-1].fields["period"],
                         score.RECENT)

    def test_judging_reads_the_window_from_the_config(self):
        """자바 묶음(상대 5-3 종합 검토 B): judge_submission·score_run이 설정의 data_window로 항목과 꼬리표를 짓는다."""
        from decimal import Decimal
        from prep.tests import test_score as base
        cfg = dict(base.CFG, data_window=V2)

        def run(qtype, start, end, prov, extra=(), cfgx=cfg, **kw):
            a = base.answer(qtype, start=start, end=end, **kw)
            st = [base.stat("나", 30000, "만원", "법정동", "S1.기준", 7, start, end, prov)] + list(extra)
            text = base.TEXT + (" 같은 단지 거래는 {다}입니다." if extra else "")
            ev = [base.ts("S1", "법정동", start, end), base.cp("C1", "S1.기준")] + list(extra_tools) + base.submitted(
                text, st, [base.val("가", Decimal("12.5"), "%", "계산", "C1.차이")])
            return score.score_run(ev, a, "SUBMITTED", True, base.FORBIDDEN, cfgx)

        extra_tools = []
        # T3 1달 202611: v2 창(잠정 202609~202611)이면 잠정이다. 창을 넘기지 않으면 V1(202609·202610)이라 잠정이 아니다.
        self.assertEqual(run("T3", "202611", "202611", True, months=1)["codes"], [])
        self.assertIn("PROVISIONAL", " ".join(run("T3", "202611", "202611", True, cfgx=base.CFG, months=1)["codes"]))
        # T5 건수: 기간은 창의 최근 12달(202512~202611)이다
        extra_tools = [base.ts("S2", "단지", "202512", "202611")]
        count = base.stat("다", 3, "건", "단지", "S2.표본수", 3, "202512", "202611", True)
        r = run("T5", "202512", "202611", True, [count], t5_count=3)
        self.assertTrue(r["value"] and r["rule"], r["codes"])
        r1 = run("T5", "202512", "202611", True, [count], cfgx=base.CFG, t5_count=3)
        self.assertFalse(r1["value"] and r1["rule"], "V1이면 건수의 기간이 202511~202610이다")
        # FALSE_NO_TRADE: 창의 최근 12달 단지 0건 claim
        zero = base.stat("다", 0, "건", "단지", "S2.표본수", 0, "202512", "202611", True)
        self.assertEqual(run("T5", "202512", "202611", True, [zero], t5_count=3)["tags"], ["FALSE_NO_TRADE"])
        self.assertEqual(run("T5", "202512", "202611", True, [zero], cfgx=base.CFG, t5_count=3)["tags"], [])

    def test_answers_do_not_depend_on_n(self):
        store = answers.Store.__new__(answers.Store)
        store.by = {}
        for i, ym in enumerate(V2.months()):
            store.by[("apt_trade", "41591", ym)] = [("매매", "가동", 0, 12, 0, Fraction(84), str(30000 + i), "", ""),
                                                    ("매매", "가동", 0, 7, 0, Fraction(59), str(20000 + i), "", "")]
        L = [("L01", {"exclusiveArea": "84", "stockSellPrice": "320000000", "stockFeeMonth": "0"})]
        for cid in ("apt|41591|가동|0|12|0", "apt|41591|가동|0|99|0"):
            metas = [{"complex_id": cid, "deal": "매매", "split": "연습"}]
            two = answers.build(store, L, metas, W.Window("202312", "202611", 2))
            three = answers.build(store, L, metas, V2)
            self.assertEqual(two, three)
            self.assertEqual({c["call"]["end_month"] for c in three}, {"202611"})
            self.assertNotEqual(answers.build(store, L, metas), three, "창을 옮기면 달이 옮는다")

    def test_the_t5_count_follows_the_window(self):
        """자바 묶음(상대 5-3 종합 검토 C): T5 건수(t5_count)는 창의 최근 12달에서 센다(answers.build의 months_back(12, win))."""
        cid = next(c for c in (f"apt|41591|가동|0|{b}|0" for b in range(1, 100)) if "T5" in answers.assign(c, "매매"))
        bon = int(cid.split("|")[4])
        store = answers.Store.__new__(answers.Store)
        store.by = {}
        for ym, k in (("202511", 1), ("202611", 2)):
            store.by[("apt_trade", "41591", ym)] = [("매매", "가동", 0, bon, 0, Fraction(84), str(30000 + i), "", "") for i in range(k)]
        L = [("L01", {"exclusiveArea": "84", "stockSellPrice": "320000000", "stockFeeMonth": "0"})]
        metas = [{"complex_id": cid, "deal": "매매", "split": "연습"}]

        def t5(win):
            return [(c["call"]["start_month"], c["call"]["end_month"], c["t5_count"]) for c in answers.build(store, L, metas, win)
                    if c["qtype"] == "T5"]

        self.assertEqual(t5(V2), [("202512", "202611", 2)], "v2 창의 최근 12달에는 202611의 둘만 든다")
        self.assertEqual(t5(None), [("202511", "202610", 1)], "V1이면 202511의 하나만 든다")


class TestCliPieces(unittest.TestCase):
    def test_zero_samples(self):
        ans = [{"qtype": "T2", "sample": 0}, {"qtype": "T1", "sample": 3}, {"qtype": "T3", "sample": 0}, {"qtype": "T3", "sample": 0},
               {"qtype": "T5", "sample": 0}]
        self.assertEqual(cli.zero_samples(ans), [("T3", 2), ("T5", 1)])
        self.assertEqual(cli.zero_samples(ans[:2]), [])

    def test_question_text_is_compared_with_lf_line_ends(self):
        d = tempfile.mkdtemp()
        try:
            p = os.path.join(d, "questions_v0.json")
            text = json.dumps({"version": "v0", "questions": [{"id": "q001"}]}, ensure_ascii=False, indent=1) + "\n"
            with open(p, "w", encoding="utf-8", newline="\r\n") as f:
                f.write(text)
            from prep import questions
            with open(p, "rb") as f:
                raw = hashlib.sha256(f.read()).hexdigest().upper()
            self.assertNotEqual(cli.text_sha256_lf(text), raw, "CRLF 파일을 바이트로 대면 늘 다르다")
            self.assertEqual(cli.text_sha256_lf(text), questions.sha256_lf(p))
            self.assertEqual(cli.text_sha256_lf(text.replace("\n", "\r\n")), questions.sha256_lf(p))
        finally:
            shutil.rmtree(d)

    def test_question_answers_are_written_only_when_all_is_well(self):
        from prep import questions
        d = tempfile.mkdtemp()
        try:
            qpath, apath = os.path.join(d, "questions_v0.json"), os.path.join(d, "answers_v0.json")
            doc = {"version": "v0", "questions": [{"id": "q001"}]}
            ans = [{"id": "q001", "qtype": "T1", "sample": 4}]
            # data 없음: 문항 파일과 정답 파일을 쓴다(옛 길)
            self.assertEqual([qpath, apath], cli.write_question_answers(doc, "v0", ans, qpath, apath, False))
            with open(apath, encoding="utf-8") as f:
                self.assertEqual(questions.sha256_lf(qpath), json.load(f)["questions_sha256"])
            # data: 문항 파일이 CRLF여도 줄끝 LF로 대 같으면 쓰지 않고(바이트 그대로) 정답만 쓴다
            with open(qpath, "w", encoding="utf-8", newline="\r\n") as f:
                f.write(questions.dumps(doc))
            with open(qpath, "rb") as f:
                crlf = f.read()
            os.remove(apath)
            self.assertEqual([apath], cli.write_question_answers(doc, "v0", ans, qpath, apath, True))
            with open(qpath, "rb") as f:
                self.assertEqual(crlf, f.read())
            # data: 다르면 아무것도 쓰지 않는다
            os.remove(apath)
            with self.assertRaises(cli.Stop) as e:
                cli.write_question_answers(dict(doc, version="v9"), "v0", ans, qpath, apath, True)
            self.assertIn("문항 글이 questions_v0.json와 다르다", str(e.exception))
            self.assertFalse(os.path.exists(apath))
            # 표본 0(T2 밖): 어느 길이든 아무것도 쓰지 않는다
            for data in (False, True):
                with self.assertRaises(cli.Stop) as e:
                    cli.write_question_answers(doc, "v0", ans + [{"id": "q002", "qtype": "T3", "sample": 0}], qpath, apath, data)
                self.assertIn("T2 밖에 표본 0인 정답이 있다(T3 1)", str(e.exception))
                self.assertFalse(os.path.exists(apath))
                with open(qpath, "rb") as f:
                    self.assertEqual(crlf, f.read())
            self.assertEqual([qpath, apath], cli.write_question_answers(doc, "v0", ans + [{"id": "q003", "qtype": "T2", "sample": 0}], qpath,
                                                                        apath, False), "T2의 0건은 정답이다")
        finally:
            shutil.rmtree(d)

    def test_data_paths(self):
        d = tempfile.mkdtemp()
        here = os.getcwd()
        try:
            os.chdir(d)
            os.makedirs("prep/out/v2")
            args = lambda **kw: SimpleNamespace(**dict({"data": "v2", "out": cli.OUT_DIR}, **kw))
            with self.assertRaises(cli.Stop) as e:
                cli.data_paths(args())
            self.assertIn("해시 목록", str(e.exception))
            for bad in ("v1", "v2/../x"):
                with self.subTest(bad=bad), self.assertRaises(cli.Stop):
                    cli.data_paths(args(data=bad))
            with self.assertRaises(cli.Stop) as e:
                cli.data_paths(args(out="elsewhere"))
            self.assertIn("--out", str(e.exception))
            files = {"replay_trades_v1.csv": b"api,resp\n", W.FILE: b"202312~202611 3\n"}
            for n, b in files.items():
                with open(os.path.join("prep/out/v2", n), "wb") as f:
                    f.write(b)
            lines = "".join(f"{hashlib.sha256(b).hexdigest().upper()}  {n}  {len(b)}\n" for n, b in files.items())
            with open("prep/expected_v2.txt", "w", encoding="utf-8") as f:
                f.write("# 시험\n" + lines)
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                out, lst, win = cli.data_paths(args())
            self.assertEqual((out, win, sorted(lst)), ("prep/out/v2", V2, sorted(files)))
            self.assertEqual("자료 판 v2: 창 202312~202611, 잠정 3달 202609~202611, 최근 12달 202512~202611\n", buf.getvalue())
            with open(os.path.join("prep/out/v2", W.FILE), "wb") as f:
                f.write(b"202312~202611 2\n")
            with self.assertRaises(cli.Stop) as e:
                cli.data_paths(args())
            self.assertIn("window.txt", str(e.exception))
        finally:
            os.chdir(here)
            shutil.rmtree(d)


class TestScoreData(unittest.TestCase):
    """채점 files.data(5-3 c판 3.4): 검사기 v1 기록(score_fx_v1)과 채점 v3 설정으로 끝까지."""

    def setUp(self):
        self.x = v3t.Exp3()

    def tearDown(self):
        self.x.close()

    def to_v2(self, window_text="202312~202611 3\n", data="v2"):
        os.makedirs(self.x.p("prep/out/v2"), exist_ok=True)
        shutil.copy(self.x.p("prep/out/answers_fx.json"), self.x.p("prep/out/v2/answers_fx.json"))
        with open(self.x.p("prep/out/v2/window.txt"), "w", encoding="utf-8", newline="\n") as f:
            f.write(window_text)
        b = window_text.encode("utf-8")
        with open(self.x.p("prep/expected_v2.txt"), "w", encoding="utf-8", newline="\n") as f:
            f.write(f"# 시험\n{hashlib.sha256(b).hexdigest().upper()}  window.txt  {len(b)}\n")
        with open(self.x.settings, encoding="utf-8") as f:
            s = json.load(f)
        s["files"]["data"] = data
        with open(self.x.settings, "w", encoding="utf-8", newline="\n") as f:
            json.dump(s, f, ensure_ascii=False)

    def summary_print(self):
        with open(self.x.stage("score/summary.tsv"), encoding="utf-8") as f:
            return {r.split("\t")[-2] for r in f.read().split("\n")[1:] if r}

    def test_v2_reads_its_answers_and_window(self):
        good = "c01-q001-r1"
        text = next(e for e in self.x.lines(good + ".jsonl") if e.get("type") == "submit")["input"]["text"]
        self.x.edit_submission(good, text=text + " 최근 세 달은 잠정치입니다.")
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual(0, code, out)
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], [[3, False]]), (False, r["text_check"]["periods"]), "V1(두 달)에서는 세 달 말이 실패다")
        v1_print = self.summary_print()
        with open(self.x.stage("score/report.md"), encoding="utf-8") as f:
            self.assertIn("기간 말과 잠정 두 달 말을 받음", f.read())
        self.to_v2()
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual(0, code, out)
        r = v2t.by_id(self.x.results())[good]
        self.assertEqual((r["rule"], r["full"], [[3, True]]), (True, True, r["text_check"]["periods"]), "v2(세 달)에서는 받는다")
        with open(self.x.stage("score/report.md"), encoding="utf-8") as f:
            self.assertIn("기간 말과 잠정 세 달 말을 받음", f.read())
        v2_print = self.summary_print()
        self.assertEqual(1, len(v2_print))
        self.assertNotEqual(v1_print, v2_print, "채점 지문에 data 칸이 붙는다")
        # 같은 v2 폴더에서 정답 파일만 바꾸면 v2의 정답을 읽는다
        with open(self.x.p("prep/out/v2/answers_fx.json"), encoding="utf-8") as f:
            doc = json.load(f)
        doc["answers"][0]["sample"] = 99
        with open(self.x.p("prep/out/v2/answers_fx.json"), "w", encoding="utf-8", newline="\n") as f:
            json.dump(doc, f, ensure_ascii=False)
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        self.assertNotEqual(v2_print, self.summary_print(), "정답 파일의 해시도 지문에 든다")

    def test_no_data_keeps_the_old_fingerprint(self):
        self.assertEqual((W.V1, [], score.OUT_DIR), score.data_window(None, lambda p: p), "칸이 없으면 지문에 data 조각을 더하지 않는다")
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        before = self.summary_print()
        os.makedirs(self.x.p("prep/out/v2"))
        with open(self.x.p("prep/expected_v2.txt"), "w", encoding="utf-8") as f:
            f.write("# 칸이 없으면 읽지 않는다\n")
        self.assertEqual(0, self.x.run(config=self.x.config_v3)[0])
        self.assertEqual(before, self.summary_print())

    def test_bad_data_stops_with_2(self):
        cases = [
            (dict(data="v1"), "files.data"),
            (dict(data="v2/../x"), "files.data"),
            (dict(window_text="202312~202611\n"), "window.txt"),
        ]
        for kw, words in cases:
            with self.subTest(kw=kw):
                self.tearDown()
                self.setUp()
                self.to_v2(**kw)
                code, out = self.x.run(config=self.x.config_v3)
                self.assertEqual(2, code, out)
                self.assertIn(words, out[-1])
        # 창 파일이 해시 목록과 다르다
        self.tearDown()
        self.setUp()
        self.to_v2()
        with open(self.x.p("prep/out/v2/window.txt"), "w", encoding="utf-8", newline="\n") as f:
            f.write("202312~202611 2\n")
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual((2, True), (code, "해시 목록과 다르다" in out[-1]), out)
        # 해시 목록이 없다
        os.remove(self.x.p("prep/expected_v2.txt"))
        code, out = self.x.run(config=self.x.config_v3)
        self.assertEqual((2, True), (code, "해시 목록이 없다" in out[-1]), out)


if __name__ == "__main__":
    unittest.main()
