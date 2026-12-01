# -*- coding: utf-8 -*-
"""순서 12 실제 답 대조(recheck)의 파이썬 쪽: 하네스 recheck가 쓴 기록 폴더의 recheck/java.tsv를, 같은 기록의 모든 제출 사건(받아들인 것과
막힌 것)에 score.report_codes를 건 셈과 제출마다 댄다. 자바 검사기 v3(Checker.reportCodes)가 채점과 같은 뜻인지를 실제 답으로 본다.
어긋남이 0이 아니면 커밋하지 않고 본시험도 돌리지 않는다(멈춤 조건).

experiment 폴더에서 `python -X utf8 -B -m prep recheck harness/settings/<설정>.json [--expect FORBIDDEN=3,LITERAL_DIRECTION=35,SOURCE=8]`으로 돌린다.

- 기록은 단계 폴더 바로 아래의 *.jsonl 모두다(채점처럼 계획과 묶지 않는다. 하네스 recheck와 같은 파일을 같은 차례로 읽는다).
- 제출 차례는 기록 안의 submit 사건 차례(1부터)다. 받아들인 제출은 accepted 앞의 마지막 submit이다(score.accepted_submission과 같은 셈).
- 자리표시자 꼴은 검사기 v1 기록부터의 1~6자 꼴이다(자바 KoText.PLACEHOLDER). 검사기 v0 기록(시운전)은 대지 않는다.
- 쓰지 않는 말은 설정 files.cards의 K10, 방향 말은 채점 설정(--config, 없으면 score_v3.json)의 direction이다.
- --expect를 주면 받아들인 제출의 코드별 수가 그 수와 같은지도 본다(채점 runs.jsonl의 답 전체 코드 수와 같아야 한다).
- 화면에는 수와 실행 ID·제출 차례만 낸다. 글은 쓰지 않는다. 쓰는 파일은 없다.
- 끝 코드: 0 어긋남 없음(기대 수를 주었으면 그것도 맞음), 3 어긋남이나 기대 수 다름, 2 설정·파일.
"""
import os

from . import numerals as numerals_mod
from . import score as S

HEAD = "\t".join(("실행", "제출") + S.REPORT_CODES + ("받아들임",))
JAVA = "recheck/java.tsv"
SHOW = 10  # 어긋난 제출을 이만큼까지 찍는다


def parse_expect(text):
    """"FORBIDDEN=3,LITERAL_DIRECTION=35,SOURCE=8" → {코드: 수}. 세 코드 모두를 한 번씩 적는다."""
    out = {}
    for part in (text or "").split(","):
        k, sep, v = part.strip().partition("=")
        if not sep or k not in S.REPORT_CODES or k in out or not v.isdigit():
            raise S.Bad(f"--expect는 {'·'.join(c + '=수' for c in S.REPORT_CODES)}를 쉼표로 잇는다: {text}")
        out[k] = int(v)
    if sorted(out) != sorted(S.REPORT_CODES):
        raise S.Bad(f"--expect에 {'·'.join(S.REPORT_CODES)}가 모두 있어야 한다: {text}")
    return out


def python_rows(stage_dir, forbidden, cfg, ph):
    """{(실행 ID, 제출 차례): [세 코드의 1·0 …, 받아들임 1·0]}, 기록 수. 파일 이름 차례로 읽는다."""
    rows, n = {}, 0
    names = sorted(f for f in os.listdir(stage_dir) if f.endswith(".jsonl") and os.path.isfile(os.path.join(stage_dir, f)))
    for name in names:
        with open(os.path.join(stage_dir, name), "rb") as f:
            lines = S.jsonl(f.read(), name)
        if not lines:
            continue
        if lines[0].get("type") != "run" or not isinstance(lines[0].get("run_id"), str):
            raise S.Bind(f"{name}의 첫 줄이 머리(type run, run_id)가 아니다")
        rid, k, last = lines[0]["run_id"], 0, None
        n += 1
        for e in lines[1:]:
            if e.get("type") == "submit":
                k += 1
                if not isinstance(e.get("input"), dict):
                    raise S.Bind(f"{rid}의 {k}번째 제출 사건에 input이 없다")
                own, _ = S.report_codes(e["input"], forbidden, cfg, ph)
                last = (rid, k)
                rows[last] = [int(c in own) for c in S.REPORT_CODES] + [0]
            elif e.get("type") == "accepted" and last is not None:
                rows[last][-1] = 1
    return rows, n


def java_rows(path):
    try:
        with open(path, "rb") as f:
            text = S.lf(f.read()).decode("utf-8")
    except FileNotFoundError:
        raise S.Bad(f"하네스 recheck의 결과가 없다: {path}. 하네스에서 recheck를 먼저 친다") from None
    lines = text.split("\n")
    if not lines or lines[0] != HEAD or lines[-1] != "":
        raise S.Bind(f"{JAVA}의 머리나 끝 줄이 하네스 recheck의 꼴이 아니다")
    rows = {}
    for i, line in enumerate(lines[1:-1], 2):
        x = line.split("\t")
        if len(x) != len(S.REPORT_CODES) + 3 or not x[1].isdigit() or any(v not in ("0", "1") for v in x[2:]) or (x[0], int(x[1])) in rows:
            raise S.Bind(f"{JAVA}의 {i}번째 줄이 꼴에 맞지 않다")
        rows[(x[0], int(x[1]))] = [int(v) for v in x[2:]]
    return rows


def run(settings_path, exp=".", config=None, expect=None, out=print):
    try:
        s = S.load_settings(settings_path)
        checker = S.checker_of(s["version"])
        if checker == "v0":
            raise S.Bad("검사기 v0 기록(시운전)은 대지 않는다. 자리표시자 꼴이 자바 검사기 v3와 다르다(1~3자)")
        want = parse_expect(expect) if expect is not None else None
        at = lambda p: p if os.path.isabs(p) else os.path.join(exp, *p.split("/"))
        cfg = S.load_config(at(config) if config else S.CONFIG_V3)
        forbidden = S.forbidden_words(at(s["files"]["cards"] + "/K10.md"))
        stage_dir = at(s["files"]["out"] + "/" + s["stage"])
        if not os.path.isdir(stage_dir):
            raise S.Bad(f"기록 폴더가 없다: {s['files']['out']}/{s['stage']}")
        py, n = python_rows(stage_dir, forbidden, cfg, numerals_mod.PLACEHOLDERS[6])
        java = java_rows(os.path.join(stage_dir, *JAVA.split("/")))
    except S.Bad as e:
        out(f"멈춤(설정이나 파일): {e}")
        return 2
    except S.Bind as e:
        out(f"멈춤(기록): {e}")
        return 2
    only_py = sorted(set(py) - set(java))
    only_java = sorted(set(java) - set(py))
    differ = sorted(k for k in set(py) & set(java) if py[k] != java[k])
    acc = [k for k in py if py[k][-1]]
    tally = lambda rows, keys: " · ".join(f"{c} {sum(rows[k][i] for k in keys)}" for i, c in enumerate(S.REPORT_CODES))
    out(f"recheck 대조(검사기 v3 세 코드, 단계 {s['stage']}, 기록의 검사기 {checker}): 기록 {n}개, 제출 파이썬 {len(py)}개·자바 {len(java)}개, "
        f"받아들인 제출 {len(acc)}개")
    out(f"코드가 난 제출: 파이썬 {tally(py, list(py))}, 자바 {tally(java, list(java))}")
    out(f"받아들인 제출의 수: 파이썬 {tally(py, acc)}, 자바 {tally(java, [k for k in java if java[k][-1]])}")
    bad = len(only_py) + len(only_java) + len(differ)
    for what, keys in (("파이썬에만 있는 제출", only_py), ("자바에만 있는 제출", only_java), ("코드가 다른 제출", differ)):
        if keys:
            out(f"{what} {len(keys)}개: " + ", ".join(f"{r}#{k}" for r, k in keys[:SHOW]) + (" …" if len(keys) > SHOW else ""))
    code = 0 if bad == 0 else 3
    out(f"어긋남 {bad}개" + ("" if bad == 0 else ". 커밋하지 않고 본시험도 돌리지 않는다"))
    if want is not None:
        got = {c: sum(py[k][i] for k in acc) for i, c in enumerate(S.REPORT_CODES)}
        same = got == want
        out("기대 수(받아들인 제출): " + " · ".join(f"{c} {want[c]}" for c in S.REPORT_CODES) + (" — 같음" if same else " — 다름"))
        if not same:
            code = 3
    return code
