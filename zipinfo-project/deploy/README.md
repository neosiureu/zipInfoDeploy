# zipinfo-project/deploy: AI 일꾼과 판 만들기를 서버에 까는 파일 (7-2)

설계: 7-2 서버 설계 f판(단위, 자리, 키 파일), 7-2 묶음 설계 b판(짓기, 묶기, 깔기).
이 폴더의 파일은 사이트 코드가 아니다. 서버(Amazon Linux 2023, systemd)에 깔 것과 그 시험이다.

## 폴더

| 자리 | 무엇 |
| --- | --- |
| `install72.sh` | 서버 풀기 스크립트. 깔기만 하고 켜지 않는다 |
| `zipinfo-check` | 점검(make 뒤, 날마다 9시 30분). 웹훅 알림. 서버에서는 `/opt/zipinfo/bin/zipinfo-check`다(저장소에서는 `bin/`이 무시 목록이라 이 자리에 둔다) |
| `units/` | systemd 단위 여섯: 일꾼, make와 타이머, 점검과 타이머, 키 확인 |
| `dropins/small/` | 2GB 서버 덧붙임 둘(힙, MemoryMax). 풀기 스크립트가 메모리를 보고 넣는다 |
| `test/` | 점검 시험(리눅스에서 `python3 test/test_check.py`, `python3 test/mutate.py`) |

## 차례

1. 서버 키우기(메모리 1.5GiB 이상, 남은 디스크 6GiB 이상)
2. PC에서 짓고 묶기: `zipinfo72.tgz`와 해시가 나온다
3. 서버에 올리고 한 줄: 해시를 대고, `~/zi72`에 풀고, `sudo bash ~/zi72/install72.sh`
4. 6번(키 넣기), 7-3(켜기)

## 서버에 놓이는 것

- `/opt/zipinfo`: `ai-service`, `ai-data`, `experiment`, `bin/zipinfo-check`, `codes/codes_snapshot.txt`(릴리스 snapshot-v1에서 받아 해시를 댄다). root, 폴더 755, 파일 644, 실행 셋 755.
- `/etc/systemd/system`: 단위 여섯(root 644). 2GB 서버면 `zipinfo-ai.service.d`, `zipinfo-make.service.d`의 `size.conf`도 놓는다.
- `/etc/zipinfo`: root 755. `data.env`, `model.env`, `token.env`, `notify.env`는 ec2-user 600이고, 안은 주석 한 줄이다. 이미 있으면 건드리지 않는다.
- `/home/ec2-user/zipinfo-data`: 자료 뿌리(ec2-user 700, 빈 것). 이미 있으면 주인과 권한만 본다.

## 다시 칠 때

- 1~3에서 멈췄으면 그냥 다시 친다(`/opt/zipinfo.new`는 처음에 지운다).
- 4·5·6에서 멈췄으면 아래 되돌리기를 친 뒤 다시 친다.
- 4가 자료 뿌리의 주인이나 권한 때문에 멈췄으면, 되돌리기는 자료 뿌리를 남긴다. 그 화면부터 본다.

## 되돌리기(켠 것이 없을 때)

```bash
sudo rm -rf /opt/zipinfo /opt/zipinfo.new /etc/systemd/system/zipinfo-ai.service.d /etc/systemd/system/zipinfo-make.service.d && sudo rm -f /etc/systemd/system/zipinfo-{ai,make,check,probe}.service /etc/systemd/system/zipinfo-{make,check}.timer && sudo systemctl daemon-reload
```

`/etc/zipinfo`(키 파일)와 자료 뿌리는 남는다. 다시 깔 때 그대로 쓴다.

## 서버에서 지킬 것

- 자료 뿌리를 쓰는 명령(`ai-data make`·`probe` 따위)은 손으로 치지 않고 단위로만 돌린다.
- 읽기만 하는 명령(`ai-data list`, `zipinfo-check`)을 손으로 칠 때는 `sudo -u ec2-user`로 친다.
