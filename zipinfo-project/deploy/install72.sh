#!/bin/bash
# install72.sh: 7-2 서버 깔기(7-2 묶음 설계 b판 7절). 깔기만 하고 켜지 않는다(enable·start 없음).
# 쓰임: zipinfo72.tgz를 ~/zi72에 푼 뒤 sudo bash ~/zi72/install72.sh
# 시험 고리(systemd가 1번 프로세스가 아닌 상자에서 시험할 때만 쓴다. 서버에서는 비워 둔다):
#   ZI_SYSTEMCTL(systemctl 대신), ZI_CGROUP_FS(cgroup 갈래), ZI_MEM_KIB(MemTotal KiB)
set -euo pipefail
umask 022

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
U=ec2-user
OPT=/opt/zipinfo
NEW=/opt/zipinfo.new
ETC=/etc/zipinfo
UNITS=/etc/systemd/system
ROOT=/home/ec2-user/zipinfo-data
CODES_URL=https://github.com/neosiureu/zipInfoDeploy/releases/download/snapshot-v1/codes_snapshot.txt
CODES_SHA=0bc23755f11c3e02f1e7fcfa8b201f7267c80fdb5819117b68582a6edb93e496
SYSTEMCTL=${ZI_SYSTEMCTL:-systemctl}
CLEAN_PATH=/usr/local/bin:/usr/bin:/bin
DOPT="-XX:+ExitOnOutOfMemoryError -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
BIG_KIB=3145728
SMALL_KIB=1572864
UNIT_NAMES=(zipinfo-ai.service zipinfo-make.service zipinfo-make.timer zipinfo-check.service zipinfo-check.timer zipinfo-probe.service)
DROPIN_DIRS=(zipinfo-ai.service.d zipinfo-make.service.d)

step() { echo "===== $1  $(TZ=Asia/Seoul date +%H:%M) ====="; }
stop() { echo "멈춤: $*"; exit 1; }

# 8701을 듣는 소켓이 있으면 0(/proc/net/tcp*의 LISTEN 0A, 포트 21FD)
listening_8701() {
    local f
    for f in /proc/net/tcp /proc/net/tcp6; do
        [ -r "$f" ] || continue
        if awk 'NR > 1 && $4 == "0A" { n = split($2, a, ":"); if (a[n] == "21FD") hit = 1 } END { exit !hit }' "$f"; then
            return 0
        fi
    done
    return 1
}

# systemctl show -p Environment 줄에서 변수 하나의 값을 꺼낸다. 덩이가 하나가 아니면 끝 코드 1.
# v252는 빈칸이 든 덩이를 따옴표로 감싼다. 덩이 차례에는 기대지 않는다.
get_env() {
    local line n
    line=$("$SYSTEMCTL" show -p Environment "$1")
    n=$(printf '%s\n' "$line" | grep -oE "(^Environment=|[ \"])$2=" | wc -l)
    [ "$n" -eq 1 ] || return 1
    if printf '%s\n' "$line" | grep -qE "\"$2="; then
        printf '%s\n' "$line" | grep -oE "\"$2=[^\"]*\"" | sed -E "s/^\"$2=//; s/\"\$//"
    else
        printf '%s\n' "$line" | grep -oE "(^Environment=| )$2=[^ ]*" | sed -E "s/^(Environment=| )$2=//"
    fi
}

echo "===== 7-2 서버 깔기  $(TZ=Asia/Seoul date '+%m/%d %H:%M') ====="

step "1 자리(읽기만)"
[ "$(id -u)" = 0 ] || stop "sudo로 친다(sudo bash $0)"
id -u "$U" >/dev/null 2>&1 || stop "$U 사용자가 없다"
mt=${ZI_MEM_KIB:-$(awk '/^MemTotal:/ {print $2}' /proc/meminfo)}
if [ "$mt" -ge "$BIG_KIB" ]; then
    SIZE=큰; AI_OPTS="-Xmx768m $DOPT"; DATA_OPTS="-Xmx512m $DOPT"; MEMMAX=1258291200
elif [ "$mt" -ge "$SMALL_KIB" ]; then
    SIZE=작은; AI_OPTS="-Xmx640m $DOPT"; DATA_OPTS="-Xmx384m $DOPT"; MEMMAX=1048576000
else
    stop "메모리가 $((mt / 1024))MiB다. 1.5GiB가 넘어야 한다. 서버 키우기를 먼저 한다"
fi
echo "메모리 $((mt / 1024))MiB: $SIZE 서버"
av=$(df -Pk /home/ec2-user | awk 'NR == 2 {print $4}')
[ "$av" -ge $((6 * 1024 * 1024)) ] || stop "남은 디스크가 $((av / 1024 / 1024))GiB다. 6GiB가 넘어야 한다(서버 키우기의 디스크 늘리기)"
echo "남은 디스크 $((av / 1024 / 1024))GiB"
jv=$(java -XshowSettings:properties -version 2>&1 | awk -F' = ' '/java.specification.version/ {print $2; exit}') || true
[ "$jv" = 21 ] || stop "자바 판이 21이 아니다(${jv:-없음})"
echo "자바 $jv: $(readlink -f "$(command -v java)")"
sv=$("$SYSTEMCTL" --version | awk 'NR == 1 {print $2}')
case $sv in ''|*[!0-9]*) stop "systemd 판을 읽지 못했다" ;; esac
[ "$sv" -ge 240 ] || stop "systemd 판이 $sv다. 240이 넘어야 한다"
cg=${ZI_CGROUP_FS:-$(stat -fc %T /sys/fs/cgroup)}
[ "$cg" = cgroup2fs ] || stop "cgroup v2가 아니다($cg)"
echo "systemd $sv, $cg"
[ ! -e "$OPT" ] || stop "$OPT가 이미 있다. 다시 깔려면 되돌리기(README)를 먼저 친다"
for u in "${UNIT_NAMES[@]}" "${DROPIN_DIRS[@]}"; do
    [ ! -e "$UNITS/$u" ] || stop "$UNITS/$u가 이미 있다. 되돌리기(README)를 먼저 친다"
done
if listening_8701; then stop "8701을 이미 누가 듣고 있다"; fi
echo "자리 지킴: 모두 맞음"

step "2 해시"
cd "$HERE"
[ -f SHA256SUMS ] && [ -f BUILD.txt ] || stop "SHA256SUMS나 BUILD.txt가 없다"
sha256sum -c --strict --quiet SHA256SUMS || stop "해시가 다른 파일이 있다(위 줄)"
listed=$(awk '{ sub(/^[0-9a-f]+  /, ""); print }' SHA256SUMS | LC_ALL=C sort)
found=$(find . -type f ! -path ./SHA256SUMS | sed 's#^\./##' | LC_ALL=C sort)
[ "$listed" = "$found" ] || stop "푼 파일 목록이 SHA256SUMS와 다르다(더하거나 빠진 파일이 있다)"
[ -z "$(find . ! -type f ! -type d)" ] || stop "파일도 폴더도 아닌 것이 있다"
echo "파일 $(wc -l < SHA256SUMS)개: 해시 같음, 더하거나 빠진 것 없음"

step "3 놓기"
rm -rf "$NEW"
mkdir -p "$NEW/bin" "$NEW/codes"
cp -r "$HERE/ai-service" "$HERE/ai-data" "$HERE/experiment" "$NEW/"
cp "$HERE/bin/zipinfo-check" "$NEW/bin/zipinfo-check"
chown -R root:root "$NEW"
find "$NEW" -type d -exec chmod 755 {} +
find "$NEW" -type f -exec chmod 644 {} +
chmod 755 "$NEW/ai-service/bin/ai-service" "$NEW/ai-data/bin/ai-data" "$NEW/bin/zipinfo-check"
grep -E '  (ai-service|ai-data|experiment|bin)/' "$HERE/SHA256SUMS" | (cd "$NEW" && sha256sum -c --strict --quiet -) || stop "놓은 자리의 해시가 다르다"
curl -fsSL -m 120 -o "$NEW/codes/codes_snapshot.txt" "$CODES_URL" || stop "지역 목록을 받지 못했다(github.com 릴리스)"
echo "$CODES_SHA  $NEW/codes/codes_snapshot.txt" | sha256sum -c --strict --quiet - || stop "지역 목록 해시가 다르다"
chmod 644 "$NEW/codes/codes_snapshot.txt"
mv "$NEW" "$OPT"
echo "놓기: $OPT 파일 $(find "$OPT" -type f | wc -l)개, 놓은 자리 해시 같음, 지역 목록 해시 같음"

step "4 자료 뿌리와 키 파일"
if [ -e "$ROOT" ]; then
    [ "$(stat -c '%U %a' "$ROOT")" = "$U 700" ] || stop "$ROOT의 주인과 권한이 $U 700이 아니다($(stat -c '%U %a' "$ROOT"))"
    echo "자료 뿌리: 있음(그대로 둠)"
else
    install -d -o "$U" -g "$U" -m 700 "$ROOT"
    echo "자료 뿌리: 만듦($U 700)"
fi
if [ -e "$ETC" ]; then
    [ "$(stat -c '%U %a' "$ETC")" = "root 755" ] || stop "$ETC의 주인과 권한이 root 755가 아니다"
else
    install -d -o root -g root -m 755 "$ETC"
fi
tmp=$(mktemp)
for f in data model token notify; do
    p=$ETC/$f.env
    if [ -e "$p" ]; then echo "$f.env: 있음(그대로 둠)"; continue; fi
    case $f in
        data) c='# MOLIT_SERVICE_KEY=, JUSO_KEY= (6번에서 sudoedit로 넣는다)' ;;
        model) c='# ANTHROPIC_API_KEY= (6번에서 sudoedit로 넣는다)' ;;
        token) c='# AI_WORKER_TOKEN= (6번에서 openssl로 만든다)' ;;
        notify) c='# ZIPINFO_WEBHOOK= (알림 길을 정하면 넣는다)' ;;
    esac
    printf '%s\n' "$c" > "$tmp"
    install -o "$U" -g "$U" -m 600 "$tmp" "$p"
    echo "$f.env: 만듦($U 600, 주석 한 줄)"
done
rm -f "$tmp"

step "5 단위"
for u in "${UNIT_NAMES[@]}"; do
    install -o root -g root -m 644 "$HERE/units/$u" "$UNITS/$u"
done
if [ "$SIZE" = 작은 ]; then
    for d in "${DROPIN_DIRS[@]}"; do
        install -d -o root -g root -m 755 "$UNITS/$d"
        install -o root -g root -m 644 "$HERE/dropins/small/$d/size.conf" "$UNITS/$d/size.conf"
    done
    echo "2GB 덧붙임 둘을 놓았다"
fi
"$SYSTEMCTL" daemon-reload
v=$(get_env zipinfo-ai.service AI_SERVICE_OPTS) || stop "zipinfo-ai.service의 AI_SERVICE_OPTS 덩이가 하나가 아니다"
[ "$v" = "$AI_OPTS" ] || stop "zipinfo-ai.service의 AI_SERVICE_OPTS가 $SIZE 서버 값과 다르다"
m=$("$SYSTEMCTL" show -p MemoryMax --value zipinfo-ai.service)
[ "$m" = "$MEMMAX" ] || stop "zipinfo-ai.service의 MemoryMax가 $MEMMAX가 아니다($m)"
v=$(get_env zipinfo-make.service AI_DATA_OPTS) || stop "zipinfo-make.service의 AI_DATA_OPTS 덩이가 하나가 아니다"
[ "$v" = "$DATA_OPTS" ] || stop "zipinfo-make.service의 AI_DATA_OPTS가 $SIZE 서버 값과 다르다"
echo "단위 여섯을 놓았다(켜지 않음). 크기 값 맞음: 일꾼 ${AI_OPTS%% *}·MemoryMax $m, make ${DATA_OPTS%% *}"

step "6 연기 시험"
T=$(runuser -u "$U" -- mktemp -d)
trap 'rm -rf "$T"' EXIT
hook=()
if [ -n "${ZI_SYSTEMCTL:-}" ]; then hook=(ZIPINFO_SYSTEMCTL="$ZI_SYSTEMCTL"); fi
as_user() { runuser -u "$U" -- env -i PATH="$CLEAN_PATH" LANG=C.UTF-8 "$@"; }

rc=0
out=$(as_user AI_SERVICE_OPTS="$AI_OPTS" "$OPT/ai-service/bin/ai-service" check --experiment "$OPT/experiment" --root "$T" 2>&1) || rc=$?
printf '%s\n' "$out"
[ "$rc" -eq 1 ] || stop "check 끝 코드가 1이 아니다($rc)"
[ "$(printf '%s\n' "$out" | grep -c '^멈춤:')" -eq 1 ] || stop "check의 멈춤 줄이 하나가 아니다"
printf '%s\n' "$out" | grep -qxF '멈춤: 모델 키 변수(ANTHROPIC_API_KEY)가 없다' || stop "check의 멈춤 줄이 모델 키 줄이 아니다"
printf '%s\n' "$out" | grep -qE '^지킴: 얼린 것: .*같음' || stop "check에 '얼린 것 … 같음' 줄이 없다"
printf '%s\n' "$out" | grep -qxF "$(head -n 1 "$HERE/BUILD.txt")" || stop "check의 빌드 줄이 BUILD.txt와 다르다"
echo "check: 맞음(끝 코드 1, 멈춤은 모델 키 하나, 얼린 것 같음, 빌드 줄 같음)"

rc=0
out=$(as_user AI_DATA_OPTS="$DATA_OPTS" "$OPT/ai-data/bin/ai-data" list --root "$T" 2>&1) || rc=$?
printf '%s\n' "$out"
[ "$rc" -eq 0 ] || stop "ai-data list 끝 코드가 0이 아니다($rc)"
printf '%s\n' "$out" | grep -qx '판 0개' || stop "ai-data list에 '판 0개' 줄이 없다"
echo "list: 맞음"

paths=()
for u in "${UNIT_NAMES[@]}"; do paths+=("$UNITS/$u"); done
vo=$(systemd-analyze verify "${paths[@]}" 2>&1) || true
if printf '%s\n' "$vo" | grep -q 'zipinfo-'; then
    printf '%s\n' "$vo" | grep 'zipinfo-'
    stop "단위 검사(systemd-analyze verify)에 걸린 줄이 있다"
fi
echo "단위 검사: 걸린 줄 없음"

rc=0
out=$(as_user "${hook[@]}" ZIPINFO_ROOT="$T" "$OPT/bin/zipinfo-check" daily 2>&1) || rc=$?
printf '%s\n' "$out"
[ "$rc" -eq 0 ] || stop "zipinfo-check daily 끝 코드가 0이 아니다($rc)"
echo "점검: 맞음(끝 코드 0. 알림 줄이 나와도 웹훅이 없어 보내지 않는다)"

runuser -u "$U" -- test -r "$ETC/data.env" -a -r "$ETC/model.env" -a -r "$ETC/token.env" -a -r "$ETC/notify.env" || stop "$U가 $ETC의 키 파일을 읽지 못한다"
echo "연기 시험: 모두 맞음"

step "7 끝"
echo "$SIZE 서버, $(head -n 1 "$HERE/BUILD.txt")"
echo "켠 것 없음. 다음은 6번(키 넣기)과 7-3(켜기)이다"
echo "===== 7-2 끝 ====="
