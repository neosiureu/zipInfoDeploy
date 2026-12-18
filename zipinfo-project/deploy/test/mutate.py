# 점검 스크립트를 일부러 틀리게 바꿔 시험이 잡는지 본다.
# 쓰임: python3 test/mutate.py (어디서 쳐도 된다. 바꾼 사본은 임시 폴더에 쓴다)
import os, subprocess, sys, tempfile
HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.path.join(HERE, '..', 'zipinfo-check'), encoding='utf-8').read()
TMP = tempfile.mkdtemp()
MUT = os.path.join(TMP, 'mut_check')
M = [
 ("한국 날짜를 빼기 다시", "TODAY=${ZIPINFO_TODAY:-$(TZ=Asia/Seoul date +%F)}", "TODAY=${ZIPINFO_TODAY:-$(date +%F)}"),
 ("토큰을 인자로", '''| curl -s -m 5 -w '\\n%{http_code}' -K - 2>/dev/null)''', '''| curl -s -m 5 -w '\\n%{http_code}' -K - -H "X-Worker-Token: $tok" 2>/dev/null)'''),
 ("사흘을 넷으로", '[ "$bad_streak" -ge 3 ]', '[ "$bad_streak" -ge 4 ]'),
 ("첫날 규칙 없앰", 'if [ "$y_kind" != "$t_kind" ]; then', 'if true; then'),
 ("도는 중을 안 거름", '[ "$k" = RUNNING ] && break', ':'),
 ("실패해도 seen 넘김", '[ -n "$NEW_SEEN" ] && [ "$SEND_FAILED" -eq 0 ]', '[ -n "$NEW_SEEN" ]'),
 ("14를 13으로", '[ "$same_streak" -ge 14 ]', '[ "$same_streak" -ge 13 ]'),
 ("까닭 줄을 읽기", '$1=="칸"{print $2; exit}', '$1=="까닭"{print $2; exit}'),
 ("하루 한 번 거르기 없앰", "'$1==t && $2==k{f=1} END{exit !f}'", "'0{f=1} END{exit !f}'"),
 ("나이 문턱 7을 14로", 'AGE_MAX=7', 'AGE_MAX=14'),
 ("이어받기를 나쁜 날로", 'if [ "$c" = 0 ] || [ "$c" = 3 ]; then break; fi', 'if [ "$c" = 0 ]; then break; fi'),
 ("디스크 비교 뒤집기", "BEGIN{exit !(f < m)}", "BEGIN{exit !(f > m)}"),
 ("실패 웹훅도 보냄으로", '[[ $HOOK_CODE =~ ^2[0-9][0-9]$ ]]', '[[ $HOOK_CODE =~ ^[0-9]+$ ]]'),
 ("head 없이 tail", 'head -n "$total" "$AL" | tail -n "$((total - seen))"', 'tail -n "$((total - seen))" "$AL"'),
 ("칸 수 거르기 없음", " | awk -F'\\t' 'NF == 4 && $1 != \"\"')", ")"),
 ("STOP 첫날 빼기", "STOP|KEY|FILE|", "KEY|FILE|"),
 ("꼴 틀린 웹훅을 보냄으로", '2) CHANNEL="웹훅 주소 꼴이 다르다"; SEND_FAILED=1 ;;', '2) CHANNEL="웹훅 주소 꼴이 다르다" ;;'),
 ("주인 지킴 없앰", 'if [ ! -O "$ROOT" ]; then', 'if false; then'),
 ("폴더 보기 없앰", '[ -x "$(dirname -- "$NOTIFY_FILE")" ] && return 1\n        return 3', 'return 1'),
 ("읽지 못함을 없음으로", '[ -r "$NOTIFY_FILE" ] || return 3', '[ -r "$NOTIFY_FILE" ] || return 1'),
 ("notify-test 실패도 0", 'echo "멈춤: 시험 알림을 보내지 못했다(HTTP ${HOOK_CODE:-000})"; exit 1', 'echo "멈춤: 시험 알림을 보내지 못했다(HTTP ${HOOK_CODE:-000})"; exit 0'),
 ("check 폴더 권한", 'umask 077', 'umask 022'),
 ("글 자르기 없앰", 'if [ "$(printf \'%s\' "$cand" | wc -c)" -gt "$TEXT_MAX" ]; then', 'if false; then'),
]
caught = 0
for name, a, b in M:
    assert src.count(a) == 1, (name, src.count(a))
    open(MUT, 'w', encoding='utf-8').write(src.replace(a, b))
    os.chmod(MUT, 0o755)
    p = subprocess.run([sys.executable, '-I', os.path.join(HERE, 'test_check.py'), MUT], capture_output=True, text=True, timeout=600)
    fails = [l for l in p.stdout.splitlines() if l.startswith('틀림:')]
    ok = p.returncode != 0 and fails
    caught += bool(ok)
    print(('잡힘' if ok else '놓침'), name, '|', fails[0][4:50] if fails else '')
print('변이 %d개 가운데 잡힘 %d개' % (len(M), caught))
os.remove(MUT)
os.rmdir(TMP)
