# -*- coding: utf-8 -*-
"""창 값과 자료 판(실제 자료 층 5-3 설계 c판 2절·3.1).

- 창: 자료가 덮는 계약 달의 첫 달~마지막 달(YYYYMM)과 잠정 길이 N(마지막 N달). 규칙은 자바 ai-core Window와 같다.
- 얼린 창 V1(202311~202610)은 잠정 두 달로 못박는다. 창 파일이 없는 길은 모두 V1이다. 옛 기록의 판정이 N에 기대기 때문이다.
- 창 파일(window.txt)은 한 줄 'YYYYMM~YYYYMM N'이다(보기: '202312~202611 3'). N이 없는 줄은 받지 않는다.
- 자료 판: 하네스 설정 files.data의 값(v2, v3, …). 폴더 prep/out/<판>/와 해시 목록 prep/expected_<판>.txt가 짝이다.
  v1은 칸이 없는 것이다(prep/out, prep/expected_v1.txt).
- 프로세스 전체의 '지금 창'은 두지 않는다. 창은 인자로만 넘긴다.
"""
import calendar
import os
import re

MONTH = re.compile(r"[0-9]{4}(?:0[1-9]|1[0-2])")
SPAN = re.compile(r"([0-9]{6})~([0-9]{6})")
LINE = re.compile(r"([0-9]{6})~([0-9]{6}) ([1-9][0-9]*)")
DATA = re.compile(r"v(?:[2-9]|[1-9][0-9]+)")
FILE = "window.txt"
OUT_DIR = "prep/out"
# report 글의 달 수(1~12달). 창 파일은 N을 창의 달 수까지 받지만 글에 쓰는 말은 여기까지다(그 밖이면 멈춘다).
KO_COUNT = ("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉", "열", "열한", "열두")


class WindowError(ValueError):
    """창 값이나 창 파일, 자료 판 이름의 꼴이 다르다."""


def _index(ym):
    return int(ym[:4]) * 12 + int(ym[4:]) - 1


def _month(i):
    return "%04d%02d" % (i // 12, i % 12 + 1)


class Window:
    """창 하나. prov_months는 기본값 없이 받는다(길이를 빠뜨려 2가 조용히 들어가는 일을 막는다)."""

    __slots__ = ("first", "last", "prov_months")

    def __init__(self, first, last, prov_months):
        if not (isinstance(first, str) and isinstance(last, str) and MONTH.fullmatch(first) and MONTH.fullmatch(last)):
            raise WindowError(f"창의 달은 YYYYMM 꼴이다: {first}~{last}")
        if isinstance(prov_months, bool) or not isinstance(prov_months, int) or prov_months < 1:
            raise WindowError(f"잠정 길이는 1 이상의 정수다: {prov_months!r}")
        if _index(last) - _index(first) + 1 < prov_months:
            raise WindowError(f"창은 첫 달이 마지막 달보다 앞이고 잠정 {prov_months}달을 담아야 한다: {first}~{last}")
        self.first, self.last, self.prov_months = first, last, prov_months

    def __eq__(self, other):
        return isinstance(other, Window) and (self.first, self.last, self.prov_months) == (other.first, other.last, other.prov_months)

    def __hash__(self):
        return hash((self.first, self.last, self.prov_months))

    def __repr__(self):
        return f"Window({self.text()})"

    def months(self):
        """창 안의 달 모두(차례대로)."""
        return [_month(i) for i in range(_index(self.first), _index(self.last) + 1)]

    def covers(self, ym):
        return self.first <= ym <= self.last

    def prov(self):
        """(잠정 첫 달, 잠정 끝 달): 마지막 N달."""
        return _month(_index(self.last) - (self.prov_months - 1)), self.last

    def provisional(self, start, end):
        """기간(start~end)이 잠정 달에 걸치는가(글자 차례, 자바 Window.provisional과 같다)."""
        a, b = self.prov()
        return start <= b and end >= a

    def back(self, n):
        """마지막 달에서 거꾸로 n달(차례대로). 정답의 기본 12달, T3의 1·3·6달."""
        if isinstance(n, bool) or not isinstance(n, int) or not 1 <= n <= _index(self.last) - _index(self.first) + 1:
            raise WindowError(f"창 안에서 셀 수 없는 달 수다: {n!r}")
        e = _index(self.last)
        return [_month(i) for i in range(e - n + 1, e + 1)]

    def recent(self):
        """최근 12달의 두 끝."""
        b = self.back(12)
        return b[0], b[-1]

    def history_start(self):
        """법정동 이력 창의 첫날(YYYYMMDD): 첫 달 1일."""
        return self.first + "01"

    def history_end(self):
        """법정동 이력 창의 끝날(YYYYMMDD): 마지막 달의 마지막 날."""
        return self.last + "%02d" % calendar.monthrange(int(self.last[:4]), int(self.last[4:]))[1]

    def span(self):
        """창 칸만('202312~202611'). version.txt의 창 값, clean_ref --window와 같은 꼴이다."""
        return f"{self.first}~{self.last}"

    def text(self):
        """창 파일 꼴('202312~202611 3')."""
        return f"{self.span()} {self.prov_months}"

    def prov_word(self):
        """report 글에 쓰는 잠정 달 수의 말(2 → '두', 3 → '세'). 1~12가 아니면 멈춘다."""
        if not 1 <= self.prov_months <= len(KO_COUNT):
            raise WindowError(f"잠정 {self.prov_months}달은 report 글에 쓰는 말이 없다(1~12달)")
        return KO_COUNT[self.prov_months - 1]


V1 = Window("202311", "202610", 2)


def parse(s, where="창 파일"):
    """창 파일의 글 → 창. 앞뒤 빈칸과 줄끝(CRLF 포함)을 뗀 뒤 한 줄 'YYYYMM~YYYYMM N'이어야 한다."""
    m = LINE.fullmatch(s.strip()) if isinstance(s, str) else None
    if m is None:
        raise WindowError(f"{where}의 꼴은 한 줄 'YYYYMM~YYYYMM N'이다(N은 잠정 길이)")
    try:
        return Window(m.group(1), m.group(2), int(m.group(3)))
    except WindowError as e:
        raise WindowError(f"{where}: {e}") from None


def parse_span(s, where="--window"):
    """창 칸만('202312~202611') → 창(잠정 길이는 쓰지 않는 길이라 1로 둔다). clean_ref --window가 쓴다."""
    m = SPAN.fullmatch(s.strip()) if isinstance(s, str) else None
    if m is None:
        raise WindowError(f"{where}의 꼴은 'YYYYMM~YYYYMM'이다")
    try:
        return Window(m.group(1), m.group(2), 1)
    except WindowError as e:
        raise WindowError(f"{where}: {e}") from None


def read(path):
    with open(path, "r", encoding="utf-8") as f:
        return parse(f.read(), os.path.basename(path))


# ---------------------------------------------------------------- 자료 판

def data_name(v, where="files.data"):
    """자료 판 이름(v2, v3, …). v1은 칸이 없는 것이라 받지 않는다."""
    if not isinstance(v, str) or not DATA.fullmatch(v):
        raise WindowError(f"{where}는 v2·v3 같은 자료 판 이름이다(v1은 칸을 두지 않는다): {v!r}")
    return v


def data_dir(v):
    """experiment 폴더에서 본 자료 폴더(prep/out/<판>)."""
    return f"{OUT_DIR}/{data_name(v)}"


def data_expected(v):
    """experiment 폴더에서 본 해시 목록(prep/expected_<판>.txt)."""
    return f"prep/expected_{data_name(v)}.txt"


def read_list(path):
    """해시 목록 → {파일 이름: (SHA-256 대문자, 바이트)}. '#' 줄과 빈 줄은 건너뛴다(줄끝은 LF·CRLF 모두 된다)."""
    out = {}
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            t = line.strip()
            if not t or t.startswith("#"):
                continue
            parts = t.split()
            if len(parts) != 3 or not re.fullmatch(r"[0-9A-Fa-f]{64}", parts[0]) or not parts[2].isdigit() or parts[1] in out:
                raise WindowError(f"{os.path.basename(path)}의 줄 꼴이 다르다")
            out[parts[1]] = (parts[0].upper(), int(parts[2]))
    return out
