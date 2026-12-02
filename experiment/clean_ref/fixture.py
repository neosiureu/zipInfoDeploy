# -*- coding: utf-8 -*-
"""실제 자료 층 2단계(설계 b판 4.3): 합성 원문과 그 기대 파일을 만든다.

experiment 폴더에서 돌린다.
    python -X utf8 -B -m clean_ref.fixture --out <폴더>
기본 꼴은 zipinfo-project/ai-data/src/test/resources/fixture에 둔 것과 같다. 다시 만들어도 같은 바이트다
(zip은 압축 없이 시각을 고정하고, gzip은 손으로 짠 저장 블록이다).

- a: 진짜 이력(frozen/codego/codego_history_v1.csv) 위. 얼린 원문이 밟지 않는 갈래를 밟는다.
- b: 작은 합성 이력 위. 진짜 이력으로 만들 수 없는 갈래(현재 코드가 둘인 동·리)를 밟는다.
- stops/<갈래>: 멈춰야 하는 입력. 파이썬(prep build와 clean_ref)이 어떻게 끝나는지 case.txt에 적고, 그대로인지 본다.
기대 파일은 clean_ref.build가 쓴다. 땅 이름은 이 코드에 적지 않고 이력에서 골라 쓴다.
"""
import argparse
import csv
import io
import os
import struct
import sys
import unicodedata
import zipfile
import zlib

from picker import codego, snapshot
from picker import juso as picker_juso
from picker.clean import NEUNG_CODES, UPPER_HWASEONG, Cleaner
from picker.codego import RENAMES
from picker.common import code_sorted, write_csv
from prep import listings, replay, validity

from . import build as ref

HISTORY = "frozen/codego/codego_history_v1.csv"
TOP = "snapshot_T"
CALLED = "2026-12-02T00:00:00+09:00"
LISTING_HEADER = ["stockName", "stockAddress", "stockForm", "stockType", "stockSellPrice", "stockFeeMonth",
                  "exclusiveArea", "currentFloor", "useApprovalDate", "complex_id", "deal", "layer", "split"]


class Raw(str):
    """XML에 그대로 넣는 조각(CDATA, 주석, 빈 요소)."""


# ---------------------------------------------------------------- 바이트 꼴

def gz(data):
    """gzip 한 덩이: 머리(시각 0, OS 255), 손으로 짠 deflate 저장 블록, CRC·길이. zlib 판과 상관없이 같은 바이트다."""
    out = bytearray(b"\x1f\x8b\x08\x00\x00\x00\x00\x00\x00\xff")
    if not data:
        out += b"\x01\x00\x00\xff\xff"
    i = 0
    while i < len(data):
        chunk = data[i:i + 65535]
        i += len(chunk)
        out += bytes([1 if i >= len(data) else 0]) + struct.pack("<HH", len(chunk), 0xFFFF ^ len(chunk)) + chunk
    out += struct.pack("<II", zlib.crc32(data) & 0xFFFFFFFF, len(data) & 0xFFFFFFFF)
    return bytes(out)


def write_zip(path, entries, tops=(TOP,)):
    """entries: [(맨 위 폴더 아래 이름, 바이트)]. 압축 없음, 시각과 속성 고정."""
    def info(name, is_dir):
        zi = zipfile.ZipInfo(name, (2026, 11, 10, 22, 42, 0))
        zi.create_system = 3
        zi.compress_type = zipfile.ZIP_STORED
        zi.external_attr = ((0o40755 << 16) | 0x10) if is_dir else (0o100644 << 16)
        return zi
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        for top in tops:
            z.writestr(info(top + "/", True), b"")
        for name, data in entries:
            z.writestr(info(name if "/" in name and name.split("/", 1)[0] in tops else tops[0] + "/" + name, False), data)


def esc(v):
    if isinstance(v, Raw):
        return str(v)
    return (v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\r", "&#13;").replace("\n", "&#10;"))


def page_xml(items, total=None, result_code="000", root="response", prolog=None):
    head = prolog if prolog is not None else '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
    body = []
    for it in items:
        body.append("<item>" + "".join(("<%s/>" % k) if v is None else "<%s>%s</%s>" % (k, esc(v), k) for k, v in it) + "</item>")
    n = len(items) if total is None else total
    xml = (f"{head}<{root}><header><resultCode>{result_code}</resultCode><resultMsg>OK</resultMsg></header>"
           f"<body><items>{''.join(body)}</items><numOfRows>100</numOfRows><pageNo>1</pageNo>"
           f"<totalCount>{n}</totalCount></body></{root}>")
    return xml.encode("utf-8") if "ISO-8859-1" not in head else xml.encode("latin-1", "xmlcharrefreplace")


def raw_entries(bundles):
    """bundles: {(api, code, ym): [쪽]}. 쪽은 (번호, 항목들) 또는 (번호, 항목들, page_xml 키워드). .done도 쓴다."""
    out = []
    for (api, code, ym), pages in sorted(bundles.items()):
        n = 0
        for p in pages:
            num, items = p[0], p[1]
            kw = p[2] if len(p) > 2 else {}
            out.append((f"raw/{api}/{code}/{ym}_p{num}.xml.gz", gz(page_xml(items, **kw))))
            n += len(items)
        out.append((f"raw/{api}/{code}/{ym}.done", f"{n}\r\n".encode("ascii")))
    return out


# ---------------------------------------------------------------- 항목

NAME = {"apt": "aptNm", "rh": "mhouseNm", "offi": "offiNm"}
KIND = {"apt_trade": "apt", "apt_rent": "apt", "rh_trade": "rh", "rh_rent": "rh", "offi_trade": "offi", "offi_rent": "offi"}


def item(api, ym, umd, **over):
    """기본 거래 하나(받은 칸 꼴). over의 값이 None이면 빈 요소, 칸 이름 앞에 '-'를 붙인 키는 그 칸을 뺀다."""
    trade = api.endswith("_trade")
    f = {}
    if trade:
        f["dealAmount"] = "12,345"
        f["cdealType"] = ""
        f["cdealDay"] = ""
    else:
        f["deposit"] = "10,000"
        f["monthlyRent"] = "0"
    f.update({"excluUseAr": "84.97", "dealYear": ym[:4], "dealMonth": str(int(ym[4:])), "dealDay": "5", "floor": "3",
              "buildYear": "2010", "jibun": "12-3", "umdNm": umd, NAME[KIND[api]]: "가상" + KIND[api]})
    if api == "apt_trade":
        f["landCd"] = "1"
        f["aptSeq"] = "11111-1"
    for k, v in over.items():
        if k.startswith("_"):
            f.pop(k[1:], None)
        else:
            f[k] = v
    return list(f.items())


def juso_row(query, results):
    """얼린 지번 검색 줄. results: [(admCd, mtYn, 본번, 부번)]. 0건이면 결과 칸이 빈 줄 하나."""
    if not results:
        return [[query, "1", "", CALLED, "0"] + [""] * 7]
    rows = []
    for i, (adm, mt, bon, bu) in enumerate(results, 1):
        rows.append([query, "1", str(i), CALLED, str(len(results)), adm, "12345", "가상로 %d" % i, mt, bon, bu,
                     "1234567890123456789012345" + str(i)])
    return rows


# ---------------------------------------------------------------- 이력에서 고르기

def first(xs):
    xs = code_sorted(xs)
    if not xs:
        raise SystemExit("고를 것이 없다")
    return xs[0]


class Pick:
    """진짜 이력에서 갈래마다 쓸 경로·코드를 코드 값 차례의 첫 것으로 고른다."""

    def __init__(self, hist):
        self.h = hist
        self.cl = Cleaner(hist)

    def full(self, resp):
        return self.cl.index(resp)[0]

    def ri(self, resp):
        return self.cl.index(resp)[1]

    def path_to(self, resp, sgg):
        """resp 아래 현재 코드가 하나이고 그 시군구가 sgg인 경로."""
        return first(p for p, cur in self.full(resp).items() if len(cur) == 1 and next(iter(cur))[:5] == sgg)

    def renamed(self, resp):
        """이름 바꾸기가 걸리는 경로의 (옛 이름 글, 바뀐 경로)."""
        inv = {v: k for k, v in RENAMES.items()}
        p = first(p for p in self.full(resp) if any(t in inv for t in p.split(" ")) and len(self.full(resp)[p]) == 1)
        return " ".join(inv.get(t, t) for t in p.split(" ")), p

    def overlap(self, resp):
        return first(n for n, hits in self.ri(resp).items() if len(set().union(*hits.values())) >= 2 and n not in self.full(resp))

    def unique_ri(self, resp):
        return first(n for n, hits in self.ri(resp).items() if len(set().union(*hits.values())) == 1 and n not in self.full(resp))

    def ri_code(self, sgg, n_current):
        return first(c for c in self.h.rows if c[:5] == sgg and c[5:] != "00000" and c in self.h._path
                     and self.h.path(c).endswith("리") and len(self.h.current_of(c)) == n_current)


# ---------------------------------------------------------------- a: 진짜 이력

def fixture_a(hist):
    pk = Pick(hist)
    b = {}
    J = []
    p_41590_to_41591 = pk.path_to("41590", "41591")
    p_41591 = pk.path_to("41591", "41591")
    p_41593 = pk.path_to("41593", "41593")
    nfd_name = unicodedata.normalize("NFD", "가상 아파트")
    # 202401: 남는 거래(API 여섯, 글 꼴, 읽기 갈래). 41590 → 41591이라 유효성 one이 된다.
    ym = "202401"
    b[("apt_trade", "41590", ym)] = [(1, [
        item("apt_trade", ym, p_41590_to_41591),
        item("apt_trade", ym, p_41590_to_41591, aptNm='쉼표, "따옴표" 이름', dealDay="05", excluUseAr="84.9700"),
        item("apt_trade", ym, " " + p_41590_to_41591 + "　", aptNm=" 앞뒤 ", dealAmount=" 1,000\u0085"),
        item("apt_trade", ym, p_41590_to_41591, aptNm="줄\r바꿈\n이름", floor="-1", buildYear="1899", excluUseAr="59"),
        item("apt_trade", ym, p_41590_to_41591, aptNm=nfd_name, floor="B1", buildYear="abc", jibun="산 7-0", landCd="2"),
        item("apt_trade", ym, p_41590_to_41591, jibun="산5", landCd="1", buildYear=None, floor=None),
        item("apt_trade", ym, p_41590_to_41591, jibun="0012-03", landCd="", _floor=None, _buildYear=None),
        item("apt_trade", ym, p_41590_to_41591, aptNm=Raw("가<!-- 주석 -->나<![CDATA[&다]]>"), floor="1", floor_dup=None),
    ])]
    # 같은 칸 둘: 뒤의 것을 쓴다(파이썬 dict)
    b[("apt_trade", "41590", ym)][0][1][7] = [kv for kv in b[("apt_trade", "41590", ym)][0][1][7] if kv[0] != "floor_dup"] + [("floor", "9")]
    # CR만 든 이름(LF가 없어도 따옴표로 싼다)
    b[("apt_trade", "41590", ym)][0][1].append(item("apt_trade", ym, p_41590_to_41591, aptNm="캐리지\r리턴"))
    for api in ("apt_rent", "rh_trade", "rh_rent", "offi_trade", "offi_rent"):
        b[(api, "41590", ym)] = [(1, [item(api, ym, p_41590_to_41591), item(api, ym, p_41590_to_41591, **(
            {"monthlyRent": "50"} if api.endswith("_rent") else {"dealAmount": "7,000"}))])]
    # 202402: 뺀 까닭
    ym = "202402"
    b[("apt_trade", "41593", ym)] = [(1, [
        item("apt_trade", ym, p_41593, dealAmount="12,34a"),
        item("apt_trade", ym, p_41593, excluUseAr="0"),
        item("apt_trade", ym, p_41593, excluUseAr="-1"),
        item("apt_trade", ym, p_41593, excluUseAr=".5"),
        item("apt_trade", ym, p_41593, excluUseAr="5."),
        item("apt_trade", ym, p_41593, dealDay=""),
        item("apt_trade", ym, p_41593, cdealType="X"),
        item("apt_trade", ym, p_41593, jibun=""),
        item("apt_trade", ym, p_41593, jibun="산"),
        item("apt_trade", ym, p_41593, jibun="12-"),
        item("apt_trade", ym, p_41593, jibun="1,2"),
        item("apt_trade", ym, p_41593, landCd="3"),
        item("apt_trade", ym, ""),
        item("apt_trade", ym, "없는동"),
        item("apt_trade", ym, p_41593, _dealAmount=None),
    ])]
    b[("rh_rent", "41593", ym)] = [(1, [
        item("rh_rent", ym, p_41593, _deposit=None),
        item("rh_rent", ym, p_41593, monthlyRent="-5"),
        item("rh_rent", ym, p_41593, monthlyRent="abc"),
    ])]
    # 202403: 해제 줄
    ym = "202403"
    b[("apt_trade", "41593", ym)] = [(1, [
        item("apt_trade", ym, p_41593, cdealType="O", cdealDay="24.03.20", landCd="2", jibun="8"),
        item("apt_trade", ym, p_41593, cdealType="O", cdealDay="", jibun="산 1-2", landCd="1"),
        item("apt_trade", ym, p_41593, cdealType="O", cdealDay="24.03.21", jibun="12-"),
        item("apt_trade", ym, p_41593, cdealType="O", cdealDay="24.03.22", landCd="7"),
        item("apt_trade", ym, p_41593, cdealType="O", aptNm='해제, "이름"', buildYear="1800", floor="x"),
    ])]
    b[("rh_trade", "41593", ym)] = [(1, [item("rh_trade", ym, p_41593, cdealType="O", cdealDay="24.03.25")])]
    b[("offi_trade", "41593", ym)] = [(1, [item("offi_trade", ym, p_41593, cdealType="O", cdealDay="24.03.26",
                                                  landCd="9")])]  # landCd는 아파트 매매에서만 본다
    # 202404: 쪽 차례(1·2·10), 거래가 없는 쪽
    ym = "202404"
    b[("apt_rent", "41593", ym)] = [
        (10, [item("apt_rent", ym, p_41593, jibun="10")]),
        (2, [item("apt_rent", ym, p_41593, jibun="2"), item("apt_rent", ym, p_41593, jibun="2-1")]),
        (1, [item("apt_rent", ym, p_41593, jibun="1")]),
        (3, []),
    ]
    # 202405·202410: 도로명주소로 정하기 — 리 겹침(41590은 202405, 41593은 202410: 정한 거래가 같은 영역·달에 겹치지 않게), 갈라진 동(41590)
    ri_items = []
    for resp, ym in (("41590", "202405"), ("41593", "202410")):
        name = pk.overlap(resp)
        choices = {p: sorted(cs) for p, cs in sorted(pk.ri(resp)[name].items())}
        codes = [c for _, cs in sorted(choices.items()) for c in cs]
        # 정함: 첫 코드만 맞는 결과, 못 정함(없음): 모두 0건, 못 정함(둘): 둘 다 맞음
        for jb, want in (("101", codes[:1]), ("102", []), ("103", codes[:2])):
            ri_items.append((resp, ym, item("rh_trade", ym, name, jibun=jb)))
            for c in codes:
                full = f"{hist.rows[c]['name']} {jb}"
                short = f"{hist.path(c)} {jb}"
                if c in want:
                    J.append(juso_row(full, [(c, "0", jb, "0")]))
                else:
                    J.append(juso_row(full, [(c, "0", "999", "0")]))
                    J.append(juso_row(short, []))
    for resp, ym in (("41590", "202405"), ("41593", "202410")):
        b[("rh_trade", resp, ym)] = [(1, [it for r, y, it in ri_items if r == resp])]
    ym = "202405"
    neung = "능동"
    up = hist.rows[UPPER_HWASEONG + "00000"]["name"]
    n_items = []
    for jb, results, short_results in (("201", [(NEUNG_CODES[0], "0", "201", "0")], None),
                                       ("202", [(NEUNG_CODES[0], "0", "202", "0"), (NEUNG_CODES[1], "0", "202", "0")], None),
                                       ("203", [], [])):
        n_items.append(item("apt_rent", ym, neung, jibun=jb))
        J.append(juso_row(f"{up} {neung} {jb}", results))
        if short_results is not None:
            J.append(juso_row(f"{neung} {jb}", short_results))
    b[("apt_rent", "41590", ym)] = [(1, n_items)]
    # 202406: 읍면 없는 리(아파트 매매 umdCd, 그 밖 API 리 이름)
    ym = "202406"
    one = pk.ri_code("41590", 1)
    zero = pk.ri_code("41590", 0)
    ri_name = hist.path(one).split(" ")[-1]
    zero_name = hist.path(zero).split(" ")[-1]
    b[("apt_trade", "41590", ym)] = [(1, [
        item("apt_trade", ym, ri_name, sggCd=one[:5], umdCd=one[5:]),
        item("apt_trade", ym, ri_name, sggCd=one[:5], umdCd=""),
        item("apt_trade", ym, ri_name, sggCd=one[:5], umdCd="99999"),
        item("apt_trade", ym, ri_name, sggCd=one[:5], umdCd="00000"),
        item("apt_trade", ym, zero_name, sggCd=zero[:5], umdCd=zero[5:]),
    ])]
    b[("rh_trade", "41591", ym)] = [(1, [item("rh_trade", ym, pk.unique_ri("41591")), item("rh_trade", ym, "없는리")])]
    # 202407: 이름 바꾸기
    ym = "202407"
    for resp in ("12330", "41597", "41591"):
        old, _new = pk.renamed(resp)
        b[("offi_rent", resp, ym)] = [(1, [item("offi_rent", ym, old, monthlyRent="30")])]
    # 202408: 41591 아래 보통 거래(유효성: 41591 영역의 다른 달)
    ym = "202408"
    b[("apt_trade", "41591", ym)] = [(1, [item("apt_trade", ym, p_41591)])]
    codes = ["41593", "41591", "12330", "41590", "41597"]
    codes_text = "﻿# 합성 코드 목록(차례가 뒤섞이고 겹친 줄과 주석, CRLF)\r\n" + "".join(
        f"{c}, 합성 #{i}\r\n" for i, c in enumerate(codes)) + "41590\r\n\r\n"
    areas = ["41590", "41591", "41593", "41597", "12330"]
    return b, J, codes_text, areas


# ---------------------------------------------------------------- b: 합성 이력

B_HISTORY = [
    ["2222000000", "가상도 옛시", "", "", "현존", "", "b"],
    ["2222010100", "가상도 옛시 가동", "", "20250101", "폐지", "", "b"],
    ["2222010200", "가상도 옛시 나동", "", "20250101", "폐지", "", "b"],
    ["2222010300", "가상도 옛시 다동", "", "20250101", "폐지", "", "b"],
    ["2222025000", "가상도 옛시 가면", "", "20250101", "폐지", "", "b"],
    ["2222025021", "가상도 옛시 가면 나리", "", "20250101", "폐지", "", "b"],
    ["2222100000", "가상도 새시", "20250101", "", "현존", "", "b"],
    ["2222110100", "가상도 새시 가동", "20250101", "", "현존", "", "b"],
    ["2222110200", "가상도 새시 나동", "20250101", "", "현존", "", "b"],
    ["2222125021", "가상도 새시 가면 나리", "20250102", "", "현존", "", "b"],
    ["2222200000", "가상도 새새시", "20250101", "", "현존", "", "b"],
    ["2222210200", "가상도 새새시 나동", "20250101", "", "현존", "", "b"],
    ["2222210300", "가상도 새새시 다동", "20250101", "", "현존", "", "b"],
    ["2222225021", "가상도 새새시 가면 나리", "20250101", "", "현존", "", "b"],
]


def fixture_b(hist):
    b = {}
    J = []
    ym = "202503"
    nari = [c for c in ("2222125021", "2222225021")]
    b[("rh_trade", "22220", ym)] = [(1, [
        item("rh_trade", ym, "가동"),
        item("rh_trade", ym, "나동"),
        item("rh_trade", ym, "가면"),
        item("rh_trade", ym, "나리", jibun="31"),
    ])]
    for c in nari:
        if c == nari[0]:
            J.append(juso_row(f"{hist.rows[c]['name']} 31", [(c, "0", "31", "0")]))
        else:
            J.append(juso_row(f"{hist.rows[c]['name']} 31", []))
            J.append(juso_row(f"{hist.path(c)} 31", []))
    b[("apt_trade", "22220", ym)] = [(1, [item("apt_trade", ym, "나리", sggCd="22220", umdCd="25021")])]
    b[("apt_trade", "22222", ym)] = [(1, [item("apt_trade", ym, "다동")])]
    codes_text = "22220\n22221\n22222\n"
    return b, J, codes_text, ["22221", "22222"]


# ---------------------------------------------------------------- 쓰기

def dedupe(groups):
    """검색어마다 처음 묶음의 줄만 둔다(한 검색어를 여러 거래가 찾는다). groups는 juso_row가 낸 줄 묶음의 목록이다."""
    seen, out = set(), []
    for g in groups:
        if g[0][0] in seen:
            continue
        seen.add(g[0][0])
        out.extend(g)
    return out


def write_inputs(d, bundles, J, codes_text, areas, history_rows=None, raw_override=None):
    os.makedirs(d, exist_ok=True)
    J = dedupe(J)
    if raw_override is not None:
        raw_override(os.path.join(d, "raw.snapshot"))
    else:
        write_zip(os.path.join(d, "raw.snapshot"), raw_entries(bundles))
    write_csv(os.path.join(d, "juso.csv"), picker_juso.HEADER, J)
    with open(os.path.join(d, "codes.txt"), "w", encoding="utf-8", newline="") as f:
        f.write(codes_text)
    rows = [["합성 %d" % i, "00000^^^가상로^^^", "1", "1", "1", "0", "84", "1", "2020-01-01",
             f"apt|{a}|가상동|0|1|0", "매매", "1", "연습"] for i, a in enumerate(areas)]
    write_csv(os.path.join(d, "listings.csv"), LISTING_HEADER, rows)
    if history_rows is not None:
        write_csv(os.path.join(d, "history.csv"), codego.HISTORY_HEADER, history_rows)


class Args:
    def __init__(self, d, history, out):
        self.snap = os.path.join(d, "raw.snapshot")
        self.codes = os.path.join(d, "codes.txt")
        self.listings = os.path.join(d, "listings.csv")
        self.history = history
        self.juso = os.path.join(d, "juso.csv")
        self.out = out


def prep_outcome(a):
    """prep build의 다듬기 길(replay.build와 validity.build)만 핀 없이 돌린다. 끝난 꼴: '통과' 또는 예외 이름."""
    try:
        codes = code_sorted(snapshot.read_codes(a.codes))
        months = snapshot.month_list()
        hist = codego.History(codego.load_history_rows(a.history))
        J = picker_juso.Juso(a.juso, "replay")
        L = listings.load(a.listings)
        areas = sorted({x["complex_id"].split("|")[1] for _, x in L})
        with snapshot.Snapshot(a.snap) as snap:
            trades, _ = replay.build(snap, hist, codes, months, J)
        validity.build(trades, hist, areas, months)
        return "통과"
    except Exception as e:  # noqa: BLE001 — 끝난 꼴을 적는다
        return type(e).__name__


def ref_outcome(a):
    try:
        ref.build(a, log=lambda *_: None)
        return "통과"
    except SystemExit as e:
        return "SystemExit"
    except Exception as e:  # noqa: BLE001
        return type(e).__name__


def stop_cases(base_bundles, J, codes_text, areas, hist):
    """(갈래, 바꾼 원문, 자바가 낼 멈춤 글의 조각, 기대 prep 끝, 기대 clean_ref 끝)."""
    pk = Pick(hist)
    p_41593 = pk.path_to("41593", "41593")
    p_41591 = pk.path_to("41591", "41591")
    p_41590_to_41591 = pk.path_to("41590", "41591")
    ym = "202409"

    def one(items, **kw):
        return {("apt_trade", "41593", ym): [(1, items, kw)]}

    cases = [
        ("month_mismatch", one([item("apt_trade", ym, p_41593, dealMonth="8")]), "계약 달이 받은 달과 다른", "ReplayError", "ReplayError"),
        ("cancel_month", one([item("apt_trade", ym, p_41593, cdealType="O", dealMonth="8")]), "해제 줄의 계약 달", "통과", "CancelMonth"),
        ("result_code", one([item("apt_trade", ym, p_41593)], result_code="99"), "resultCode", "ValueError", "ValueError"),
        ("total_count", one([item("apt_trade", ym, p_41593)], total="x"), "totalCount", "ValueError", "ValueError"),
        ("not_response", one([item("apt_trade", ym, p_41593)], root="error"), "response가 아니다", "ValueError", "ValueError"),
        ("juso_missing", {("rh_trade", "41590", ym): [(1, [item("rh_trade", ym, pk.overlap("41590"), jibun="777")])]},
         "얼린 파일에 없는 검색어", "FrozenError", "FrozenError"),
        ("multi_source", {("apt_trade", "41590", ym): [(1, [item("apt_trade", ym, p_41590_to_41591)])],
                          ("apt_trade", "41591", ym): [(1, [item("apt_trade", ym, p_41591)])]},
         "후보가 둘 이상", "MultiSource", "MultiSource"),
        ("doctype", one([item("apt_trade", ym, p_41593, aptNm=Raw("&e;"))],
                        prolog='<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE response [<!ENTITY e "실체">]>'),
         "DOCTYPE이 든 쪽은 받지 않는다", "통과", "통과"),
        ("latin1", one([item("apt_trade", ym, p_41593)], prolog='<?xml version="1.0" encoding="ISO-8859-1"?>'),
         "인코딩 선언이 UTF-8이 아니다", "통과", "통과"),
    ]
    # 원문에는 그 갈래의 묶음만 둔다(멈춤은 그 묶음에서 난다). 다른 입력은 a와 같다.
    out = [(name, dict(extra), frag, want_prep, want_ref) for name, extra, frag, want_prep, want_ref in cases]
    # 맨 위 폴더 둘(zip을 따로 짠다)
    out.append(("two_tops", None, "맨 위 폴더가 하나가 아니다", "ValueError", "ValueError"))
    return out


def make(root):
    if os.path.exists(root):
        raise SystemExit("멈춤: 결과 폴더가 이미 있다(덮어쓰지 않는다)")
    hist = codego.History(codego.load_history_rows(HISTORY))
    # a
    a_b, a_j, a_codes, a_areas = fixture_a(hist)
    da = os.path.join(root, "a")
    write_inputs(da, a_b, a_j, a_codes, a_areas)
    ref.build(Args(da, HISTORY, os.path.join(da, "expected")), log=lambda *_: None)
    # b
    db = os.path.join(root, "b")
    os.makedirs(db)
    write_csv(os.path.join(db, "history.csv"), codego.HISTORY_HEADER, B_HISTORY)
    hb = codego.History(codego.load_history_rows(os.path.join(db, "history.csv")))
    b_b, b_j, b_codes, b_areas = fixture_b(hb)
    write_inputs(db, b_b, b_j, b_codes, b_areas)
    ref.build(Args(db, os.path.join(db, "history.csv"), os.path.join(db, "expected")), log=lambda *_: None)
    # 멈춤 갈래: a의 입력에 원문만 바꾼다
    lines = ["갈래\t자바 멈춤 글\tprep build\tclean_ref"]
    for name, bundles, frag, want_prep, want_ref in stop_cases(a_b, a_j, a_codes, a_areas, hist):
        d = os.path.join(root, "stops", name)
        if bundles is None:
            small = {k: v for k, v in a_b.items() if k == ("apt_trade", "41591", "202408")}
            write_inputs(d, None, a_j, a_codes, a_areas, raw_override=lambda p: write_zip(
                p, [(TOP + "/" + n, x) for n, x in raw_entries(small)] + [("other/x.txt", b"x")], tops=(TOP, "other")))
        else:
            write_inputs(d, bundles, a_j, a_codes, a_areas)
        args = Args(d, HISTORY, os.path.join(d, "out_py"))
        got_prep, got_ref = prep_outcome(args), ref_outcome(args)
        if os.path.exists(args.out):
            for n in os.listdir(args.out):
                os.remove(os.path.join(args.out, n))
            os.rmdir(args.out)
        if (got_prep, got_ref) != (want_prep, want_ref):
            raise SystemExit(f"멈춤: {name}의 파이썬 끝이 기대와 다르다: prep {got_prep}, clean_ref {got_ref}")
        lines.append(f"{name}\t{frag}\t{got_prep}\t{got_ref}")
    with open(os.path.join(root, "stops", "cases.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(prog="clean_ref.fixture")
    ap.add_argument("--out", required=True)
    return make(ap.parse_args(argv).out)


if __name__ == "__main__":
    sys.exit(main())
