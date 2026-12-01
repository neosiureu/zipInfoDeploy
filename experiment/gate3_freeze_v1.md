# 관문 3 얼림 (본시험 전, 2026-11-30)

만들기 설계안 11절의 관문 3이고, 06 규칙(`experiment/example_listing_rule_v1.md`) 7절 6이다. 본시험(단계 `main`) 전에 계획서, 질문 글, 코드와 얼린 것을 이 커밋(순서 12)으로 남긴다. 앞 커밋은 `b385d0d0475cc502dfc6e949a114cb014b64f2a3`(순서 11d)다.

- 판단 규칙은 사전 등록 글 셋에 있다. 채점·통계는 `experiment/prep/prereg_score_v0.md`(주 가설과 정한 차례는 8절), 답변 판정은 `experiment/harness/prereg_judge_v0.md`, ⑤는 `experiment/harness/prereg_memory_v0.md`다.
- 커밋한 뒤 이 파일, 채점 사전 등록 글, 본시험 설정 둘(`experiment/harness/settings/main_v3.json`, `experiment/prep/score_v3_main.json`)의 raw 주소를 Wayback에 남긴다. 커밋 해시와 Wayback 주소는 실험 기록(velog)에 적는다.

## 1. 이 커밋에서 처음 올리는 질문 글

| 파일 | 바이트 | 줄 | 담는 것 |
|---|---:|---:|---|
| `experiment/questions/templates_v0.json` | 3,699 | 40 | 틀 문장 25개(사용자 20, AI 5) |
| `experiment/questions/templates_v0_edits.md` | 9,769 | 97 | 틀 문장의 원문·최종·바꾼 곳(순서 7b 메모 1.1) |
| `experiment/questions/questions_v0.json` | 54,451 | 1,580 | 문항 225개(연습 75, 본시험 150) |
| `experiment/questions/intent_clauses_v0.json` | 6,877 | 305 | ⓪ 의도 절 표(틀 문장마다, 순서 8b) |
| `experiment/intents/intent_lists_v1.json` | 6,047 | 354 | ⓪ 목록 v1(연습 뒤에 고친 판, 순서 11b-1) |

- 틀 문장·문항·의도 절 표·목록 v1은 그동안 `.gitignore`로 git 밖에 두었다. 이 커밋에서 `experiment/questions/.gitignore`와 `experiment/intents/.gitignore`를 지웠다. 두 파일은 이 일만 하던 파일이다.
- 문항 파일과 정답 파일은 `prep questions`가 틀 문장 파일과 매물 자료로 쓴다. 순서 7b에 파이썬 3.11·3.12·3.13이 같은 바이트를 냈다.
- 틀 문장 파일과 의도 절 표는 하네스 시험 `TemplatesCheckTest`·`IntentClausesCheckTest`가 5절과 같은 값으로 묶는다.
- 원문·최종·바꾼 곳은 순서 7b 메모 1.1을 옮긴 것이다. 최종 글 25개는 틀 문장 파일과 글자까지 같다.

## 2. git 밖에 남는 것

- 정답 파일 `experiment/prep/out/answers_v0.json`(95,890바이트)이다. `prep/out`은 다시 만드는 자료라 git 밖이다.
    - 그 안의 `questions_sha256`은 1절 문항 파일의 값이고, 채점이 그것을 본다.
- 거래 재생 저장소·묶음·유효성 표·매물 입력·주소 질의 다섯은 `experiment/prep/expected_v1.txt`(순서 2)가 묶는다.
- 4절의 본시험 채점 지문에는 채점 코드·설정과 정답·문항·카드 K10·틀 문장·의도 절 표·같은 실수 표·매물 입력의 해시가 든다.

## 3. 앞 커밋에서 올려 얼린 것

- 카드 v1(`experiment/cards/v1`, 열 장, 순서 11b-2)이다. 5단계의 카드 v0(`stage5_freeze_v1.md` 5절)과 값이 다른 것은 K05·K09다.
- 얼린 기억과 좋아요는 `harness/frozen/memory_v0.json`(순서 11b-2), 같은 실수 표는 `harness/frozen/mistakes_v0.json`(순서 11b-2)이다.
- 판정 v1 지시문 `harness/judge/judge_v1.md`(순서 11b-1)와 설정의 `judge` 칸, 판 설정 v1 `variants/variants_v1.json`(순서 11d), 수사 사전 `prep/numerals.py`(11d에 마지막으로 고침)다.
- 검사기 v3(ai-core `RuleWords`·`Checker`), 실제 답 대조, 채점·통계 코드, 본시험 설정 둘은 이 커밋에서 바꾸거나 처음 올린다. 파일 목록은 `experiment/harness/해시목록_순서12.txt`다.

## 4. 미리 센 지문

- **본시험 채점 지문:** `0FCBC0BF9C9B727855F32F88D4DEBF35B687C6DE856EB1DC50EA3D501C3E5503`(채점 사전 등록 글 1절)
- **판정 v1 지문:** `F7E5C9A7619BB0EE48BD35A291CA0FD6670BE3546704ED2B191391D566F04E04`(판정 사전 등록 글 2절, 11c·11d와 같다)
- **본시험 요청 지문:** 하네스 `plan settings/main_v3.json`이 판 설정 v1의 판 모두를 찍는다. 돌리는 것은 c02·c09·c11·c12다.
    - 요청 지문에는 판 설정, 시스템 글, 도구 설명, 모델·캐시 설정, 턴 상한, 도구 자료, ai-core 코드, 의존성이 든다. 카드를 쓰는 판에는 카드, ⓪ 판에는 목록, ⑤ 판에는 기억도 든다.
    - 실행 지문은 이 값에 문항의 키와 글을 더해 센다.

```
c01 172DAFABDA2FFA550025E6AA0A212A4339864A13F13A0C2FF6212ADA0680940A
c02 1155CF925F3B73E8AD759B9046104CB5A7550561D9D04EF2A69349FEE8629ED7
c03 CF06FC4BEB9E65DF112308672F60B0F7EE0A4A979F2D6A91D8A634B831BB5D57
c04 E94565308BE0C9F60D73A02171E8365A92B8EC57D84F08F4010F83B6B1943907
c05 96A0716C0D631D059C1FB197C8B76588276454DF39380AFE81253D990AA7E224
c06 C418CAFDE040E42919152351818182F41C0584E2826FFEF2FC56C4C224A7398A
c07 F58194BA165929CC70EC8E683940DBD7E1345BE42B5AD3CBD3E272396E7BCDC5
c08 3C345297114A3D4A0028C16233A1DFFD31D5E3E27BE12801F45DC8F8BCA13E09
c09 C879D0717F902A6B07C434251811562CB7D20D386A58D1E768FD19CB0438359A
c10 28D8B623FB47855C9C33EF87170DAE27B3B1808E9A8B3DB1A46C24ACD8277AB9
c11 325504B18A72EE0CB8FE2CF085512667B6F625524523EF30E16619911E9BC1B6
c12 DD197A56CD9B4F5800594F25AEC9C0F003BC34448B9BDC3B6B370E9B960F93A6
```

## 5. 파일별 SHA-256

저장소에 든 바이트의 값이다(이 파일 자신은 뺀다). raw 주소로 받은 파일과 같다. 정답 파일은 git 밖의 값이다. Windows에서 줄 끝을 CRLF로 꺼낸 파일은 값이 다르다.

```
B7605248DE6E8F3E8147BA27275565026B73D56AAC424DFFD192BD0FAA9E32D7  experiment/questions/templates_v0.json
3CA356F91410E033E0C9B678DC5CE1B2861B6FF48DA29E01E01D9DFFC20AE5A4  experiment/questions/templates_v0_edits.md
E1DD62397E39E71D3A9CBDDF7F6490B2C05C2FC00AB74FE422FA0880BDD1B8C4  experiment/questions/questions_v0.json
CAAE9F30BEE0677B0EE77B6A53477CEECAE06083EB26F7F298EFB45D2591A2E8  experiment/questions/intent_clauses_v0.json
3E0E7FD2DFED1F48A9FE728EDCB44BE4A3647E54C8F4454E21AF6F6C88FD08A2  experiment/intents/intent_lists_v1.json
1866BB13A7CDF8C5484693DDDEE7B1D864D0B7F119C9C28F2A29A34717E6AA90  experiment/prep/out/answers_v0.json
3DC2AEF952C4158A38FE20BFA988A2959D008D59206D2E99E85F839F97BA26EB  experiment/cards/v1/K01.md
B669AA7B8E787953C5D0C5C08C0C6DF5FA037A34700DCC8BBC9AEF852C29D485  experiment/cards/v1/K02.md
A9C944A41F74406AA09CFD9CA1DD8D02708E6D2C34B93C7AF4DF9A817360AF2D  experiment/cards/v1/K03.md
1CF8C12744C0DAA58F6C7250F4B70DBE93DC43EF5718CC160C626062592367D7  experiment/cards/v1/K04.md
1BD77A08944A93632AF3E7BB07DC16A0F641CFE7C032CAACDBD35B069D12BF1F  experiment/cards/v1/K05.md
A4CD4AE2ED2DADB42F774BD011057B66D335490297F476B6E30DF3F231929DFC  experiment/cards/v1/K06.md
7B5DB3B562EA230A91DEA6DDABA18A4293779BCA59377A16DC90393C3288FF9D  experiment/cards/v1/K07.md
4D2A2C61FD6F6CA7341677F8C9CB91786C78C00DA2B80FE8A4C1440169D29C5B  experiment/cards/v1/K08.md
B1C942F07A9496F39BB4E05B00F9AC972FF7DB5451CFC1B773435B51AEB1EA88  experiment/cards/v1/K09.md
A849093925D09852156321EB526517E2668786BB15945273C3E0C45D97E02906  experiment/cards/v1/K10.md
0C74B76B92C79427794D62A81A3FFE3817530E8ECE31B281BF7477EE7E32BA67  experiment/harness/frozen/memory_v0.json
936B11A8A9BC300CA5559750C4C5A5791C3E064CFDC8704556F7968016990918  experiment/harness/frozen/mistakes_v0.json
360F93C1EEDB5F64AD2DC8CD7982FC93AA7F0CB705478D8272B7F28FBD599815  experiment/harness/judge/judge_v1.md
6A07BE972F66F7E068C55013DA28D8EF46FF372B4D02012F0D1BC167DB6124B3  experiment/variants/variants_v1.json
9C43B06423928940305D8E21A9068F9EB12DE44994CC545E1ECAA419D8212A02  experiment/prep/numerals.py
27D49B6B4DFF350A3CFFBEDF10A1C4F4102B32FE077E9EE558E034A23F8EAE3E  experiment/prep/prereg_score_v0.md
C485B9A8F189D9CAA3A4E164C30B88889AEC15B27F32B0DA2CF7D8BAC7670F24  experiment/harness/prereg_judge_v0.md
DDE61C7AA1996FF0C766C59D63F2C4FF1F77A6E9DCE06A157E278FCF7DC4B3B7  experiment/harness/prereg_memory_v0.md
F75C4252AD0075374DA47712AA22E61FF116FA2004A20307A4C719C249ABEA87  experiment/harness/settings/main_v3.json
5CBD5808C5AA3336313B751111EF1A677A1C07A788F37F25E7AFBE424CECE266  experiment/prep/score_v3_main.json
```
