# zipinfo-check 시험. 가짜 자료 뿌리, 가짜 systemctl, 가짜 health·웹훅 서버로 돌린다.
# 쓰임: python3 -I test_check.py <zipinfo-check 경로>
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

# 쓰임: python3 test/test_check.py [점검 스크립트]. 인자가 없으면 ../zipinfo-check를 본다.
SCRIPT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'zipinfo-check'))
TOKEN = "ab" * 32
HOOK_PATH = "/hook/secret-path-xyz"
BASE = tempfile.mkdtemp(prefix="zc_")
REAL_CURL = shutil.which("curl")
FAILS = []


class State:
    health = {"ready": True, "paused": None, "version": {"id": "v20261214-051500"}, "build": "B",
              "spentToday": 0.0123, "running": 0, "queued": 0}
    hook_code = 200
    hooks = []


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path != "/v1/health":
            self.send_response(404); self.end_headers(); return
        if self.headers.get("X-Worker-Token") != TOKEN:
            self.send_response(401); self.end_headers(); self.wfile.write(b'{"error":"TOKEN"}'); return
        b = json.dumps(State.health, separators=(",", ":")).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json"); self.end_headers()
        self.wfile.write(b)

    def do_POST(self):
        n = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(n)
        State.hooks.append((self.path, body))
        self.send_response(State.hook_code); self.end_headers()


srv = HTTPServer(("127.0.0.1", 0), H)
PORT = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()

# 가짜 systemctl과 argv를 적는 curl
BIN = os.path.join(BASE, "bin")
os.makedirs(BIN)
with open(os.path.join(BIN, "systemctl"), "w") as f:
    f.write('#!/bin/bash\n'
            'case "$1:$2" in\n'
            '  is-enabled:zipinfo-ai.service) echo "${STUB_AI_ENABLED:-disabled}" ;;\n'
            '  is-active:zipinfo-ai.service) echo "${STUB_AI_ACTIVE:-inactive}" ;;\n'
            '  is-active:zipinfo-make.service) echo "${STUB_MAKE_ACTIVE:-inactive}" ;;\n'
            '  *) echo unknown ;;\n'
            'esac\n')
ARGV_LOG = os.path.join(BASE, "argv.log")
with open(os.path.join(BIN, "curl"), "w") as f:
    f.write('#!/bin/bash\nprintf "%%s\\n" "$*" >> "%s"\nexec "%s" "$@"\n' % (ARGV_LOG, REAL_CURL))
# head·tail 심: SHIM_APPEND_FILE을 마지막 인자로 받으면 읽기 바로 앞에 한 줄을 덧붙인다(한 번만).
# 점검이 줄을 센 뒤 일꾼이 알림을 쓴 것과 같다.
for x in ("head", "tail"):
    with open(os.path.join(BIN, x), "w") as f:
        f.write('#!/bin/bash\n'
                'last="${@: -1}"\n'
                'if [ -n "${SHIM_APPEND_FILE:-}" ] && [ "$last" = "$SHIM_APPEND_FILE" ] && [ ! -e "$SHIM_FLAG" ]; then\n'
                '  printf "%%s\\n" "$SHIM_LINE" >> "$SHIM_APPEND_FILE"; : > "$SHIM_FLAG"\n'
                'fi\n'
                'exec "%s" "$@"\n' % shutil.which(x))
for x in ("systemctl", "curl", "head", "tail"):
    os.chmod(os.path.join(BIN, x), 0o755)


def new_root(name):
    r = os.path.join(BASE, name)
    os.makedirs(os.path.join(r, "failed"))
    return r


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def make_last(root, day, id_, code, kind):
    write(os.path.join(root, "make_last.txt"),
          "날짜\t시작\t끝\t판\t끝코드\t갈래\n%s\t%sT05:10:00\t%sT06:05:00\t%s\t%d\t%s\n" % (day, day, day, id_, code, kind))


def run(root, mode, today, _prefix=None, **env):
    e = {"PATH": BIN + ":/usr/bin:/bin", "ZIPINFO_ROOT": root, "ZIPINFO_TODAY": today,
         "ZIPINFO_NOW": today + "T09:30:00", "ZIPINFO_SYSTEMCTL": os.path.join(BIN, "systemctl"),
         "ZIPINFO_TOKEN_FILE": os.path.join(BASE, "token.env"), "ZIPINFO_NOTIFY_FILE": os.path.join(BASE, "none.env"),
         "ZIPINFO_WORKER_URL": "http://127.0.0.1:%d" % PORT, "ZIPINFO_DISK_MIN_GB": "0"}
    e.update(env)
    p = subprocess.run((_prefix or []) + ["bash", SCRIPT, mode], capture_output=True, text=True, env=e)
    return p.returncode, p.stdout + p.stderr


def check(name, cond, out=""):
    if cond:
        print("맞음:", name)
    else:
        print("틀림:", name)
        print(out)
        FAILS.append(name)


write(os.path.join(BASE, "token.env"), "AI_WORKER_TOKEN=%s\n" % TOKEN)
open(ARGV_LOG, "w").close()

# 1. 쓰임과 자료 뿌리
c, o = run(BASE + "/없음", "make", "2026-12-14")
check("자료 뿌리 없음 → 1", c == 1 and "자료 뿌리가 없다" in o, o)
c, o = run(new_root("r_usage"), "x", "2026-12-14")
check("쓰임 틀림 → 2", c == 2, o)
ro = new_root("r_owner")
os.chown(ro, 65534, 65534)
c, o = run(ro, "daily", "2026-12-14")
check("자료 뿌리의 주인이 아니면 → 1, 아무것도 만들지 않음", c == 1 and "자료 뿌리의 주인으로 친다" in o
      and sorted(os.listdir(ro)) == ["failed"], o)
os.chown(ro, 0, 0)

# 2. 빈 자료 뿌리(make): 알림 없음
r = new_root("r_fresh")
c, o = run(r, "make", "2026-12-14")
check("빈 뿌리 make → 0, 알림 없음, 일꾼 꺼둠", c == 0 and "알림" not in o and "일꾼 꺼둠" in o and "보냄: 없음" in o, o)

# 3. 빈 뿌리(daily): 오늘 줄 없음, 판 없음
c, o = run(r, "daily", "2026-12-14")
check("daily: NO_RUN과 판 없음 알림", c == 0 and "오늘 make 줄이 없다" in o and "판이 없다" in o, o)
c, o = run(r, "daily", "2026-12-14")
check("같은 날 다시: 이미 보냄으로만", c == 0 and "알림(오늘 이미 보냄): 오늘 make 줄이 없다" in o and "\n알림: " not in o, o)
c, o = run(r, "daily", "2026-12-15")
check("이튿날 NO_RUN 이어짐: 첫날 알림 없음", c == 0 and "오늘 make 줄이 없다" not in o, o)
c, o = run(r, "daily", "2026-12-16")
check("사흘 NO_RUN: 사흘 알림", c == 0 and "make가 3일 이어 끝나지 못했다" in o, o)

# 4. 도는 중(daily)
r = new_root("r_running")
c, o = run(r, "daily", "2026-12-14", STUB_MAKE_ACTIVE="activating")
check("make 도는 중이면 NO_RUN 알림 없음", c == 0 and "오늘 make 줄이 없다" not in o and "RUNNING" in open(r + "/check/make_days.tsv").read(), o)

r = new_root("r_running2")
run(r, "daily", "2026-12-14")
run(r, "daily", "2026-12-15")
c, o = run(r, "daily", "2026-12-16", STUB_MAKE_ACTIVE="activating")
check("이틀 NO_RUN 뒤 오늘 도는 중: 사흘 알림 없음", c == 0 and "이어 끝나지" not in o, o)

# 5. 완료
r = new_root("r_done")
make_last(r, "2026-12-14", "v20261214-051000", 0, "DONE")
write(r + "/current", "v20261214-051000\n")
c, o = run(r, "make", "2026-12-14")
check("완료: 알림 없음, 판 나이 0", c == 0 and "알림" not in o and "판 v20261214-051000 나이 0" in o, o)
c, o = run(r, "daily", "2026-12-14")
check("완료 뒤 daily: 알림 없음", c == 0 and "알림" not in o, o)

# 6. MULTI_SOURCE: 첫날, 이어짐, 사흘, 14일
r = new_root("r_multi")
write(r + "/current", "v20261201-051000\n")
import datetime
d0 = datetime.date(2026, 12, 1)
outs = []
for i in range(14):
    d = (d0 + datetime.timedelta(days=i)).isoformat()
    vid = "v%s-051000" % d.replace("-", "")
    make_last(r, d, vid, 1, "MULTI_SOURCE")
    write(r + "/failed/%s.txt" % vid, "판\t%s\n시각\tx\n까닭\t비밀 글\n갈래\tMULTI_SOURCE\n칸\t7\n" % vid)
    outs.append(run(r, "make", d))
c, o = outs[0]
check("MULTI_SOURCE 첫날 알림(칸 7)", c == 0 and "make 멈춤 MULTI_SOURCE(판 v20261201-051000, 칸 7)" in o, o)
c, o = outs[1]
check("이튿날: 첫날 알림 없음, 사흘 알림 없음", c == 0 and "make 멈춤" not in o and "이어 끝나지" not in o, o)
c, o = outs[2]
check("사흘째: 사흘 알림", c == 0 and "make가 3일 이어 끝나지 못했다" in o, o)
c, o = outs[12]
check("13일째: 14일 알림 없음", c == 0 and "14일" not in o and "MultiSource" not in o, o)
c, o = outs[13]
check("14일째: 14일 알림", c == 0 and "(MULTI_SOURCE, 칸 7)로 14일 멈췄다" in o, o)
check("까닭 줄을 내지 않음", all("비밀 글" not in x[1] for x in outs))
c, o = outs[13]
check("판 나이 13일 알림", "판 나이 13일(판 v20261201-051000)" in o, o)

# 7. 칸 수가 바뀌면 14일 이어짐이 끊긴다
r = new_root("r_multi2")
for i in range(14):
    d = (d0 + datetime.timedelta(days=i)).isoformat()
    vid = "v%s-051000" % d.replace("-", "")
    make_last(r, d, vid, 1, "MULTI_SOURCE")
    write(r + "/failed/%s.txt" % vid, "판\t%s\n갈래\tMULTI_SOURCE\n칸\t%d\n" % (vid, 7 if i != 5 else 8))
    c, o = run(r, "make", d)
check("칸 수가 하루 다르면 14일 알림 없음", "14일 멈췄다" not in o, o)

# 8. 이어받기(3)는 나쁜 날이 아니다
r = new_root("r_resume")
for i, (code, kind) in enumerate([(1, "STOP"), (3, "RESUME"), (1, "STOP"), (1, "STOP")]):
    d = (d0 + datetime.timedelta(days=i)).isoformat()
    make_last(r, d, "없음", code, kind)
    c, o = run(r, "make", d)
check("이어받기가 끼면 사흘이 끊긴다(STOP 둘)", "이어 끝나지" not in o, o)

# 8b. STOP(키 변수 빔 따위)은 첫날 알린다(7-0 설계 c·d판의 첫날 알림)
r = new_root("r_stop")
outs = []
for i in range(3):
    d = (d0 + datetime.timedelta(days=i)).isoformat()
    make_last(r, d, "없음", 1, "STOP")
    outs.append(run(r, "make", d))
check("STOP 첫날 알림", outs[0][0] == 0 and "make 멈춤 STOP(판 없음)" in outs[0][1], outs[0][1])
check("STOP 이튿날은 첫날 알림 없음", "make 멈춤 STOP" not in outs[1][1], outs[1][1])
check("STOP 사흘째 사흘 알림", "make가 3일 이어 끝나지 못했다(오늘 STOP)" in outs[2][1], outs[2][1])

# 9. make_last 꼴이 다름
r = new_root("r_bad")
write(r + "/make_last.txt", "날짜\t시작\t끝\t판\t끝코드\t갈래\n2026-12-14\tx\ty\t../../etc\t0\tDONE\n")
c, o = run(r, "make", "2026-12-14")
check("make_last 꼴 다름 알림", c == 0 and "make_last.txt의 꼴이 다르다" in o and "../" not in o, o)

# 10. alerts.tsv
r = new_root("r_alerts")
lines = ["2026-12-14T05:%02d:00\tservice\tK05\t글 %d\n" % (i, i) for i in range(2)]
write(r + "/alerts.tsv", "".join(lines))
c, o = run(r, "make", "2026-12-14")
check("새 알림 줄 둘", c == 0 and o.count("알림: 알림 줄: service K05") == 2 and "글 0" not in o, o)
c, o = run(r, "make", "2026-12-14")
check("다시 돌면 새 줄 없음", c == 0 and "알림 줄" not in o, o)
with open(r + "/alerts.tsv", "a", encoding="utf-8") as f:
    for i in range(7):
        f.write("2026-12-14T06:%02d:00\thistory-check\tHISTORY\t글\n" % i)
c, o = run(r, "make", "2026-12-14")
check("일곱 줄은 묶어서 하나", c == 0 and "알림 줄 7개: HISTORY 7" in o, o)
write(r + "/alerts.tsv", "2026-12-15T01:00:00\tservice\tPAUSED\t글\n")
c, o = run(r, "make", "2026-12-15")
check("파일이 줄면 처음부터", c == 0 and "알림 줄: service PAUSED" in o, o)

# 10b. 쓰다 깨진 꼬리(줄바꿈 없음)는 다음 점검 몫이고, 깨진 줄은 버린다
r = new_root("r_tail")
write(r + "/alerts.tsv", "2026-12-14T05:00:00\tservice\tPAUSED\t글\n2026-12-14T05:01:00\tservice\tJUSO_KEY\t글\n"
      "2026-12-14T05:02:00\tserv")
c, o = run(r, "make", "2026-12-14")
check("깨진 꼬리: 앞 두 줄을 모두 알림", c == 0 and "알림 줄: service PAUSED" in o and "알림 줄: service JUSO_KEY" in o
      and o.count("알림: 알림 줄") == 2, o)
with open(r + "/alerts.tsv", "a", encoding="utf-8") as f:   # Alerts.append: 끝이 줄바꿈이 아니면 앞에 줄바꿈
    f.write("\n2026-12-14T06:00:00\tservice\tK05\t글\n")
c, o = run(r, "make", "2026-12-14")
check("깨진 줄은 버리고 새 줄 하나만", c == 0 and o.count("알림: 알림 줄") == 1 and "알림 줄: service K05" in o
      and "?" not in o.split("보냄")[0].split("\n", 1)[1], o)

# 10c. 센 뒤 읽기 앞에 덧붙은 줄은 이번에 읽지 않고, 앞 줄을 놓치지 않는다
r = new_root("r_race")
write(r + "/alerts.tsv", "2026-12-14T05:00:00\tservice\tPAUSED\t글\n2026-12-14T05:01:00\tservice\tJUSO_KEY\t글\n")
shim = dict(SHIM_APPEND_FILE=r + "/alerts.tsv", SHIM_FLAG=r + "/shim_flag",
            SHIM_LINE="2026-12-14T05:02:00\tservice\tK05\t글")
c, o = run(r, "make", "2026-12-14", **shim)
check("덧붙임: 센 두 줄을 알리고 새 줄은 아직", c == 0 and "service PAUSED" in o and "service JUSO_KEY" in o
      and "service K05" not in o and os.path.exists(r + "/shim_flag"), o)
c, o = run(r, "make", "2026-12-14")
check("덧붙임: 다음 점검이 새 줄을 한 번", c == 0 and o.count("알림: 알림 줄") == 1 and "service K05" in o, o)
c, o = run(r, "make", "2026-12-14")
check("덧붙임: 그다음은 없음", c == 0 and "알림 줄" not in o, o)
write(r + "/alerts.tsv", "2026-12-15T01:00:00\tservice\tPAUSED\t글\n2026-12-15T02:00:00\t<b>\tbad kind\t글\n")
c, o = run(r, "make", "2026-12-15")
check("이상한 곳·갈래는 ?로", c == 0 and "알림 줄: ? ?" in o and "<b>" not in o, o)

# 11. 일꾼
r = new_root("r_worker")
make_last(r, "2026-12-14", "v20261214-051000", 0, "DONE")
write(r + "/current", "v20261214-051000\n")
c, o = run(r, "make", "2026-12-14", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active")
check("일꾼 ready true, 돈 0.0123", c == 0 and "ready true" in o and "돈 0.0123" in o and "알림" not in o, o)
State.health = dict(State.health, ready=False, paused="CREDIT")
c, o = run(r, "make", "2026-12-14", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active")
check("paused 알림", c == 0 and "일꾼 ready가 false이다(paused CREDIT)" in o, o)
write(os.path.join(BASE, "token_bad.env"), "AI_WORKER_TOKEN=%s\n" % ("cd" * 32))
c, o = run(r, "make", "2026-12-14", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active",
           ZIPINFO_TOKEN_FILE=os.path.join(BASE, "token_bad.env"))
check("틀린 토큰 → HTTP 401 알림", c == 0 and "HTTP 401" in o, o)
c, o = run(r, "make", "2026-12-14", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active",
           ZIPINFO_WORKER_URL="http://127.0.0.1:9")
check("서버 없음 → 답하지 않는다", c == 0 and "health가 답하지 않는다" in o, o)
c, o = run(r, "make", "2026-12-14", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="failed")
check("단위 failed 알림", c == 0 and "일꾼이 failed이다" in o, o)
write(os.path.join(BASE, "token_q.env"), 'AI_WORKER_TOKEN="%s"\r\n' % TOKEN)
State.health = dict(State.health, ready=True, paused=None)
c, o = run(r, "make", "2026-12-15", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active",
           ZIPINFO_TOKEN_FILE=os.path.join(BASE, "token_q.env"))
check("따옴표·CR이 붙은 토큰 파일도 읽음", c == 0 and "ready true" in o, o)
write(os.path.join(BASE, "token_x.env"), "OTHER=1\n")
c, o = run(r, "make", "2026-12-15", STUB_AI_ENABLED="enabled", STUB_AI_ACTIVE="active",
           ZIPINFO_TOKEN_FILE=os.path.join(BASE, "token_x.env"))
check("토큰 없음 알림", c == 0 and "토큰 파일을 읽지 못했거나" in o, o)

# 12. 디스크
r = new_root("r_disk")
c, o = run(r, "make", "2026-12-14", ZIPINFO_DISK_MIN_GB="1000000")
check("디스크 문턱 알림", c == 0 and "남은 공간" in o, o)

# 13. 웹훅: 보냄, 실패면 다시 보냄, 디스코드는 content
State.hooks.clear()
r = new_root("r_hook")
write(r + "/alerts.tsv", "2026-12-14T05:00:00\tservice\tK05\t글\n")
write(os.path.join(BASE, "notify.env"), "ZIPINFO_WEBHOOK=http://127.0.0.1:%d%s\n" % (PORT, HOOK_PATH))
State.hook_code = 500
c, o = run(r, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("웹훅 500 → 실패, 끝 코드 0", c == 0 and "보냄: 웹훅 실패(HTTP 500)" in o, o)
check("실패면 sent.tsv에 적지 않음", open(r + "/check/sent.tsv").read() == "", "")
check("실패면 alerts_seen을 넘기지 않음", not os.path.exists(r + "/check/alerts_seen"), "")
State.hook_code = 204
c, o = run(r, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("다시 보내 성공", c == 0 and "보냄: 웹훅" in o and "알림 줄: service K05" in o and "오늘 make 줄이 없다" in o, o)
path, body = State.hooks[-1]
j = json.loads(body.decode("utf-8"))
check("웹훅 몸은 JSON text, 알림 둘", path == HOOK_PATH and "text" in j and j["text"].startswith("[zipinfo] ")
      and "- 알림 줄: service K05" in j["text"], body.decode("utf-8"))
c, o = run(r, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("같은 날 다시: 보낼 것 없음", c == 0 and "보냄: 없음" in o and len(State.hooks) == 2, o)
argv = open(ARGV_LOG).read()
check("curl 인자에 토큰·웹훅 길이 없음(health 부름 포함)", "/v1/health" not in argv and TOKEN not in argv
      and "secret-path" not in argv and argv.count("-K -") >= 5, argv)
check("화면에 웹훅 길·토큰 없음", "secret-path" not in o and TOKEN not in o, o)
write(os.path.join(BASE, "notify_bad.env"), 'ZIPINFO_WEBHOOK=http://example.com/"x\n')
r2 = new_root("r_hook2")
c, o = run(r2, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify_bad.env"))
check("웹훅 주소 꼴 다름", c == 0 and "보냄: 웹훅 주소 꼴이 다르다" in o and "example.com" not in o, o)
check("꼴이 다르면 sent에 적지 않음", open(r2 + "/check/sent.tsv").read() == "", "")
c, o = run(r2, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("주소를 고치면 그날 알림을 보냄", c == 0 and "보냄: 웹훅" in o and "\n알림: 오늘 make 줄이 없다" in o, o)

# 13a. notify-test
State.hook_code = 204
n0 = len(State.hooks)
c, o = run(BASE + "/없는 뿌리", "notify-test", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("notify-test 보냄(자료 뿌리 없이도)", c == 0 and "시험 알림을 보냈다(HTTP 204)" in o and len(State.hooks) == n0 + 1
      and "시험 알림" in json.loads(State.hooks[-1][1].decode("utf-8"))["text"], o)
State.hook_code = 500
c, o = run(BASE, "notify-test", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"))
check("notify-test 실패 → 1", c == 1 and "보내지 못했다(HTTP 500)" in o, o)
State.hook_code = 204
c, o = run(BASE, "notify-test", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify_bad.env"))
check("notify-test 꼴 다름 → 1", c == 1 and "웹훅 주소 꼴이 다르다" in o and "example.com" not in o, o)
c, o = run(BASE, "notify-test", "2026-12-14")
check("notify-test 주소 없음 → 1", c == 1 and "웹훅 주소가 없다" in o, o)
check("notify-test 화면에 웹훅 길 없음", all("secret-path" not in x for x in (o,)), o)
# 13b. notify.env가 있는데 읽지 못함(권한을 뺀 root로, 다른 주인의 600 파일)
NOPRIV = ["setpriv", "--bounding-set=-all", "--inh-caps=-all"]
nf = os.path.join(BASE, "notify_locked.env")
write(nf, "ZIPINFO_WEBHOOK=http://127.0.0.1:%d%s\n" % (PORT, HOOK_PATH))
os.chown(nf, 65534, 65534)
os.chmod(nf, 0o600)
State.hook_code = 204
r5 = new_root("r_locked")
write(r5 + "/alerts.tsv", "2026-12-14T05:00:00\tservice\tPAUSED\t글\n")
n0 = len(State.hooks)
c, o = run(r5, "daily", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf)
check("읽지 못함: 실패로 보고 sent·seen을 넘기지 않음", c == 0 and "보냄: notify.env를 읽지 못한다" in o
      and open(r5 + "/check/sent.tsv").read() == "" and not os.path.exists(r5 + "/check/alerts_seen")
      and len(State.hooks) == n0, o)
c, o = run(BASE, "notify-test", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf)
check("notify-test 읽지 못함 → 1, 까닭이 맞음", c == 1 and "읽지 못한다" in o and "주소가 없다" not in o, o)
os.chown(nf, 0, 0)
c, o = run(r5, "daily", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf)
check("권한을 고치면 그날 알림을 모두 보냄(PAUSED 포함)", c == 0 and "보냄: 웹훅" in o and len(State.hooks) == n0 + 1
      and "service PAUSED" in json.loads(State.hooks[-1][1].decode("utf-8"))["text"], o)
# 13c. notify.env가 든 폴더를 지나지 못함(파일은 644로 멀쩡함)
for name, owner, mode in (("다른 주인 700", 65534, 0o700), ("자기 것 000", 0, 0o000)):
    dd = os.path.join(BASE, "nd_%o" % mode)
    os.makedirs(dd, exist_ok=True)
    nf2 = os.path.join(dd, "notify.env")
    write(nf2, "ZIPINFO_WEBHOOK=http://127.0.0.1:%d%s\n" % (PORT, HOOK_PATH))
    os.chmod(nf2, 0o644)
    os.chown(dd, owner, owner)
    os.chmod(dd, mode)
    r6 = new_root("r_dir_%o" % mode)
    write(r6 + "/alerts.tsv", "2026-12-14T05:00:00\tservice\tPAUSED\t글\n")
    n0 = len(State.hooks)
    c, o = run(r6, "daily", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf2)
    check("폴더를 지나지 못함(%s): 실패로 보고 sent·seen을 넘기지 않음" % name, c == 0
          and "보냄: notify.env를 읽지 못한다" in o and open(r6 + "/check/sent.tsv").read() == ""
          and not os.path.exists(r6 + "/check/alerts_seen") and len(State.hooks) == n0, o)
    c, o = run(BASE, "notify-test", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf2)
    check("notify-test 폴더를 지나지 못함(%s) → 1" % name, c == 1 and "읽지 못한다" in o and "주소가 없다" not in o, o)
    os.chmod(dd, 0o755)
    os.chown(dd, 0, 0)
    c, o = run(r6, "daily", "2026-12-14", _prefix=NOPRIV, ZIPINFO_NOTIFY_FILE=nf2)
    check("폴더를 고치면 그날 알림을 보냄(%s)" % name, c == 0 and "보냄: 웹훅" in o and len(State.hooks) == n0 + 1, o)
r4 = new_root("r_hook3")
write(r4 + "/alerts.tsv", "".join("2026-12-14T05:%02d:00\tservice\tK05\t글\n" % i for i in range(3)))
n0 = len(State.hooks)
c, o = run(r4, "daily", "2026-12-14", ZIPINFO_NOTIFY_FILE=os.path.join(BASE, "notify.env"), ZIPINFO_TEXT_MAX="260",
           LANG="C", LC_ALL="C")
path, body = State.hooks[-1]
try:
    j = json.loads(body.decode("utf-8"))
    good = len(State.hooks) == n0 + 1 and j["text"].endswith("- (더 있음: check_last.txt)") \
        and len(j["text"].encode("utf-8")) <= 260 + 60 and o.count("\n알림: ") >= 4
except (UnicodeDecodeError, ValueError, KeyError):
    good = False
check("긴 글은 알림 줄 단위로 자름(C 로캘에서도 UTF-8이 깨지지 않음)", c == 0 and good, body.decode("utf-8", "replace") + "\n" + o)

# 13b. 날짜를 주지 않으면 한국 날짜
r3 = new_root("r_tz")
e = {"PATH": BIN + ":/usr/bin:/bin", "ZIPINFO_ROOT": r3, "ZIPINFO_SYSTEMCTL": os.path.join(BIN, "systemctl"),
     "ZIPINFO_DISK_MIN_GB": "0", "ZIPINFO_NOTIFY_FILE": os.path.join(BASE, "none.env")}
from zoneinfo import ZoneInfo
now = datetime.datetime.now(datetime.timezone.utc)
kst_day = now.astimezone(ZoneInfo("Asia/Seoul")).date()
for zone in ("Etc/GMT+12", "Etc/GMT-14", "UTC"):
    if now.astimezone(ZoneInfo(zone)).date() != kst_day:
        break
e["TZ"] = zone
make_last(r3, kst_day.isoformat(), "v%s-051000" % kst_day.strftime("%Y%m%d"), 0, "DONE")
p = subprocess.run(["bash", SCRIPT, "make"], capture_output=True, text=True, env=e)
check("한국 날짜로 오늘 make 줄을 make_days에 적음", (kst_day.isoformat() + "\t") in open(r3 + "/check/make_days.tsv").read(), p.stdout)
kst = (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(hours=9)).date().isoformat()
check("날짜를 주지 않으면 한국 날짜(서버 TZ=%s)" % zone, zone != "UTC" and p.returncode == 0 and p.stdout.startswith(kst + "T"), p.stdout)

# 14. 상태 파일 권한
st = os.stat(r + "/check/sent.tsv").st_mode & 0o777
check("상태 파일 600", st == 0o600, oct(st))
st = os.stat(r + "/check").st_mode & 0o777
check("check 폴더 700", st == 0o700, oct(st))

print("틀림 %d개" % len(FAILS), FAILS)
srv.shutdown()
shutil.rmtree(BASE)
sys.exit(1 if FAILS else 0)
