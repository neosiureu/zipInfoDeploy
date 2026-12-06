# -*- coding: utf-8 -*-
"""실제 자료 층 2단계(설계 b판 2.4·2.5): 스냅샷 원문을 파이썬 규칙으로 다듬어 다섯 파일을 쓴다. 핀은 없다.

experiment 폴더에서 돌린다.
    python -X utf8 -B -m clean_ref.build --snap <zip> --codes <txt> --listings <csv> --history <csv> --juso <csv> --out <폴더> [--window <창>]

- 재생 파일 셋(replay_trades_v1.csv, replay_bundles_v1.csv, validity_v1.csv)은 prep build와 같은 함수로 쓴다
  (replay.build·write, validity.build·write). 그래서 얼린 원문이면 prep/expected_v1.txt와 같은 바이트다.
- 해제 줄 파일(cancels_v1.csv)과 셈 파일(summary_v1.txt)은 이 모듈이 쓴다. 파이썬에 만드는 코드가 없던 것이다.
- 자바(zipinfo-project/ai-data)는 같은 다섯 파일을 같은 바이트로 써야 한다. 4단계 차분 시험도 이것을 쓴다.
- 화면에는 수와 해시만 낸다. 거래 줄, 이름, 주소는 내지 않는다.
- --window 202312~202611(실제 자료 층 5-3 c판 3.5): 그 창으로 달 목록, 법정동 이력 창(첫 달 1일~마지막 달 말일), 셈 파일의 창 줄을
  만든다. 창 칸만 받는다(잠정 길이는 다듬기가 쓰지 않는다). 주지 않으면 얼린 창 202311~202610 그대로다.
"""
import argparse
import os
import sys

from picker import codego, snapshot
from picker import juso as picker_juso
from picker.clean import KIND, NAME_FIELD, TRADE_APIS, Cleaner, Drop, Pending, fields, read_amount, read_int, read_jibun
from picker.cli import resolve_pending
from picker.common import code_sorted, sha256_file, write_csv, write_text
from prep import listings, replay, validity
from prep import window as window_mod

CANCEL_HEADER = ["api", "resp", "ym", "day", "deal", "jibun", "name", "area", "floor", "build_year", "raw_umd",
                 "amount", "deposit", "monthly_rent", "cdeal_day"]
OUT_FILES = ["replay_trades_v1.csv", "replay_bundles_v1.csv", "validity_v1.csv", "cancels_v1.csv", "summary_v1.txt"]
CANCEL_DROP = "해제(O)"
# 셈 파일에 적는 도로명주소 갈래 이름(파이썬 Pending.why → 셈 파일 이름). 땅 이름을 셈 파일에 넣지 않는다.
WHY_LABEL = {"리 겹침": "리 겹침", "능동 구 정하기": "갈라진 동"}


class CancelMonth(RuntimeError):
    """해제 줄의 계약 달이 받은 달과 다르다(설계 b판 2.3 10의 셋째: prep build에는 없는 멈춤)."""


def _blank(v):
    return "" if v is None else v


def cancel_row(api, resp, ym, item):
    """'해제(O)'로 빠진 줄 하나. (줄, None) 또는 (None, 열쇠를 못 만든 까닭).

    그 줄은 다듬기 차례에서 금액·면적·계약일·층·건축년도 읽기를 이미 지났다(clean의 차례). 같은 읽기를 다시 건다.
    지번과 landCd는 정상 줄과 같은 읽기다. 열쇠를 만든 줄만 계약 달을 본다(정상 줄도 남긴 줄만 본다).
    """
    f = fields(item)
    j = read_jibun(f.get("jibun", ""))
    if j is None:
        return None, "지번을 못 읽음"
    mtn, bon, bu = j
    if api == "apt_trade":
        lc = f.get("landCd", "")
        if lc == "1":
            mtn = 0
        elif lc == "2":
            mtn = 1
        elif lc != "":
            return None, "landCd 값을 모름"
    y, m, d = (read_int(f.get(k, "")) for k in ("dealYear", "dealMonth", "dealDay"))
    if y * 100 + m != int(ym):
        raise CancelMonth("해제 줄의 계약 달이 받은 달과 다르다")
    floor = read_int(f.get("floor", ""))
    build = read_int(f.get("buildYear", ""))
    if build is not None and build < 1900:
        build = None
    amount = read_amount(f.get("dealAmount", ""))
    return [api, resp, ym, d, "매매", picker_juso.jibun_text(mtn, bon, bu), f.get(NAME_FIELD[KIND[api]], ""),
            f.get("excluUseAr", ""), _blank(floor), _blank(build), f.get("umdNm", ""), amount, "", "",
            f.get("cdealDay", "")], None


def tally(snap, hist, codes, months, J):
    """재생 파일과 같은 차례로 돌며 셈과 해제 줄을 모은다. (셈 dict, 해제 줄 목록)"""
    cl = Cleaner(hist)
    c = {"bundles": 0, "pages": 0, "items": 0, "kept": 0, "dropped": 0, "unresolved": 0}
    reasons, pend, cancel_skip = {}, {}, {}
    cancels = []
    for api in code_sorted(snapshot.APIS):
        for code in codes:
            for ym in months:
                key = (api, code, ym)
                c["bundles"] += 1
                c["pages"] += len(snap.pages.get(key, {}))
                for page, item in snap.items(key):
                    c["items"] += 1
                    res = cl.clean(api, code, ym, page, item)
                    if isinstance(res, Drop):
                        c["dropped"] += 1
                        reasons[res.reason] = reasons.get(res.reason, 0) + 1
                        if res.reason == CANCEL_DROP:
                            row, why = cancel_row(api, code, ym, item)
                            if row is None:
                                cancel_skip[why] = cancel_skip.get(why, 0) + 1
                            else:
                                cancels.append(row)
                        continue
                    if isinstance(res, Pending):
                        rec, _gu = resolve_pending(res, hist, J, cl)
                        k = (WHY_LABEL[res.why], "정함" if rec is not None else "못 정함")
                        pend[k] = pend.get(k, 0) + 1
                        if rec is None:
                            c["unresolved"] += 1
                            continue
                    c["kept"] += 1
    return c, reasons, pend, cancel_skip, cancels


def summary_text(inputs, c, reasons, pend, cancel_skip, n_cancels, n_validity, months=None):
    """셈 파일의 글. 자바도 이 꼴 그대로 쓴다(탭으로 가른 줄, LF). months가 None이면 얼린 창의 달이다."""
    months = snapshot.month_list() if months is None else months
    lines = ["# 실제 자료 층 2단계 다듬기 셈(파이썬 clean_ref와 자바 ai-data가 같은 꼴로 쓴다)"]
    for name, h in inputs:
        lines.append(f"입력\t{name}\t{h}")
    lines.append(f"창\t{months[0]}~{months[-1]}")
    for label, k in (("묶음", "bundles"), ("쪽", "pages"), ("받은 거래", "items"), ("남긴 거래", "kept"),
                     ("뺀 거래", "dropped"), ("못 정한 거래", "unresolved")):
        lines.append(f"{label}\t{c[k]}")
    for r in sorted(reasons):
        lines.append(f"뺀 까닭\t{r}\t{reasons[r]}")
    for why in ("리 겹침", "갈라진 동"):
        for st in ("정함", "못 정함"):
            lines.append(f"도로명주소\t{why}\t{st}\t{pend.get((why, st), 0)}")
    lines.append(f"해제 줄\t파일\t{n_cancels}")
    for why in ("지번을 못 읽음", "landCd 값을 모름"):
        lines.append(f"해제 줄\t{why}\t{cancel_skip.get(why, 0)}")
    lines.append(f"유효성 줄\t{n_validity}")
    return "\n".join(lines) + "\n"


def build(args, log=print):
    if os.path.exists(args.out):
        raise SystemExit(f"멈춤: 결과 폴더가 이미 있다(덮어쓰지 않는다): {os.path.basename(os.path.normpath(args.out))}")
    codes = code_sorted(snapshot.read_codes(args.codes))
    if getattr(args, "window", None):
        try:
            w = window_mod.parse_span(args.window)
        except window_mod.WindowError as e:
            raise SystemExit(f"멈춤: {e}") from None
        months = snapshot.month_list(w.first, w.last)
        hist = codego.History(codego.load_history_rows(args.history), w.history_start(), w.history_end())
    else:
        months = snapshot.month_list()
        hist = codego.History(codego.load_history_rows(args.history))
    J = picker_juso.Juso(args.juso, "replay")
    L = listings.load(args.listings)
    areas = sorted({x["complex_id"].split("|")[1] for _, x in L})
    with snapshot.Snapshot(args.snap) as snap:
        trades, bundles = replay.build(snap, hist, codes, months, J)
        c, reasons, pend, cancel_skip, cancels = tally(snap, hist, codes, months, J)
    # 두 번 돈 셈이 재생 파일의 묶음 합과 같아야 한다
    sums = [sum(int(b[i]) for b in bundles) for i in range(3, 7)]
    if sums != [c["items"], c["kept"], c["dropped"], c["unresolved"]] or len(bundles) != c["bundles"] or len(trades) != c["kept"]:
        raise SystemExit("멈춤: 셈이 재생 파일의 묶음 합과 다르다")
    rows = validity.build(trades, hist, areas, months)
    os.makedirs(args.out)
    out = {n: os.path.join(args.out, n) for n in OUT_FILES}
    replay.write(trades, bundles, out["replay_trades_v1.csv"], out["replay_bundles_v1.csv"])
    validity.write(rows, out["validity_v1.csv"])
    write_csv(out["cancels_v1.csv"], CANCEL_HEADER, cancels)
    inputs = [("snap", sha256_file(args.snap)), ("codes", sha256_file(args.codes)), ("listings", sha256_file(args.listings)),
              ("history", sha256_file(args.history)),
              ("juso", sha256_file(args.juso) if os.path.exists(args.juso) else "없음")]
    write_text(out["summary_v1.txt"], summary_text(inputs, c, reasons, pend, cancel_skip, len(cancels), len(rows), months))
    log(f"묶음 {c['bundles']}, 쪽 {c['pages']}, 받은 {c['items']}, 남긴 {c['kept']}, 뺀 {c['dropped']}, 못 정함 {c['unresolved']}, "
        f"해제 줄 {len(cancels)}(열쇠 못 만듦 {sum(cancel_skip.values())}), 유효성 {len(rows)}")
    for n in OUT_FILES:
        log(f"{sha256_file(out[n])}  {n}  {os.path.getsize(out[n])}")
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(prog="clean_ref.build")
    for name in ("snap", "codes", "listings", "history", "juso", "out"):
        ap.add_argument("--" + name, required=True)
    ap.add_argument("--window", default=None, help="창 칸(YYYYMM~YYYYMM). 주지 않으면 얼린 창 202311~202610")
    return build(ap.parse_args(argv))


if __name__ == "__main__":
    sys.exit(main())
