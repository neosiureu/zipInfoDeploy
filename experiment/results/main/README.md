# 본시험 결과 (`experiment/results/main`)

본시험(단계 `main`, 설정 v3, 2026-12-01)의 결과 파일 일곱이다. 하네스와 채점기가 `experiment/harness/runs/main/`에 쓴 파일을 그대로 옮겼다. 그 폴더는 git 밖이다(`experiment/harness/.gitignore`).

- 잰 구성, 판단 기준, 질문 글은 관문 3 커밋 `64142bbba2046d602f73220e16b0132b73e00166`에 있다.
    - 얼림 파일: `experiment/gate3_freeze_v1.md`
    - 사전 등록 글: `experiment/prep/prereg_score_v0.md`(8절이 정한 차례다)
    - 본시험 설정: `experiment/harness/settings/main_v3.json`
    - 채점 설정: `experiment/prep/score_v3_main.json`
- 판단은 `score/report.md` 2절 끝에 있다. 정한 차례 셋을 모두 넘어 비열등이다.

## 파일

| 파일 | 내용 | SHA-256(줄 끝을 LF로 맞춤) |
| --- | --- | --- |
| `run.log` | 돌리기 기록. 시작 줄, 실행마다 한 줄(차례, 실행 ID, 끝난 꼴, 턴, 쓴 돈 누계), 끝 줄 | `EDEC7D740C2A2146F1167AC4F29AE6F2F6ADF7D5FD605516E45F6D4218D71B4F` |
| `plan.txt` | 계획. 판, 문항 수, 회차, 모델·캐시 설정, 요청 지문 열둘 | `60A2619D427EA09AD2BE65DFF9FC1610338FE716D47760E9851AE3790CCB701F` |
| `summary.tsv` | 판마다 끝남·실패 갈래·도구 오류·토큰·돈 | `FB98D39F346179E46D01E095A222EDED8CB3FAB373C2ED4FECC702AFCB2D973B` |
| `score/report.md` | 채점 보고. 판마다 완전 정답, 비교, 정한 차례의 판단(2절 끝), 15.9 지표, 비용 | `E34A3949EE67F48BBE887B13A375A7C416962E271BDE571A26D6E6571D3CB244` |
| `score/stats.tsv` | 판·비교 × 결과 × 칸마다 값, 95% 구간, 분수, 빈 뽑기 | `DCEDC0F4EC77D4F6CC6F3E5D0D9CB235C93976F68EF9A88571B3C499781785DB` |
| `score/metrics.tsv` | 15.9 지표, 비용, 진단의 분자·분모 | `D7B7FE1DA99A3E025B3C88FAD2BAC4CAA61142415E42CD81C8AC108D95DB5A59` |
| `score/runs.jsonl` | 실행마다 채점 줄(1,200줄). 항목별 맞음, 코드, 판정, 첫 시도, 거절, 비용 | `CB6D97DB8AF5F6577E51B9C748B7C884AC72C3887630C0E9E79F42485CECBD38` |

- 질문 글과 모델의 답 글은 어느 파일에도 없다. 매물은 키(`L01` 꼴), 질문은 ID(`q001` 꼴)로만 나온다. 키와 질문의 짝은 `experiment/questions/questions_v0.json`에 있다.
- `run.log`는 PC에서 줄 끝이 CRLF로 쓰였고, git에는 LF로 들어간다. 위 해시는 줄 끝을 LF로 맞춘 값이다.

## 올리지 않은 것

- 실행 기록(`experiment/harness/runs/main/` 바로 아래의 `.jsonl`): 모델의 답 글과 도구 결과가 들어 있다.
- 판정 폴더(`experiment/harness/runs/main/judge`): 판정 모델에 보낸 질문과 답 글이 들어 있다.
- 정답 파일(`experiment/prep/out/answers_v0.json`): git 밖이다. 해시는 얼림 파일 5절에 있다.
