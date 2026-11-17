---
name: core-capacity-confirm
description: 개선을 마친 Core의 후보값 C로 15분 실행과 대기 20만 명 확정 실행을 돌려 내세울 수용량 N을 정한다
disable-model-invocation: true
argument-hint: "[prod-ecs|prod|local] [C users/sec] [prod-ecs: Core 대수]"
---

# Core 수용량 확정

`/core-capacity`(개선)는 30초 사다리와 3분 확인으로 후보값 C를 찾고 병목을 고치는 반복이다. 이 스킬은 고칠 만큼 고쳐
최대치에 이르렀다고 사용자가 판단한 뒤 한 번 쓴다. C가 오래 버티는지 보고, 통과한 값을 "초당 N명"으로 내세울 숫자로 정한다
(사용자 결정 2026-11-17: 개선 중에는 30초 사다리 + 3분 확인, 장시간은 마지막에).

경로는 ticket 저장소 루트 기준이다. 아래는 여기 옮기지 않고 그대로 따른다.

- 준비(환경 켜기, 측정 계정, 15초 멈춤 확인, `-CheckOnly`, 예열), 실행 명령, 실행 사이, 진단, 멈춤 규칙:
  대상에 맞는 [production.md](../core-capacity/production.md) 또는 [local.md](../core-capacity/local.md)
- 판정 기준, 15분·확정을 하는 이유, 내세울 숫자의 뜻: [core-capacity.md](../../../docs/core-capacity.md) 7단계와 "내세울 숫자"
- 진단과 보고 형식, 일지: [core-capacity SKILL.md](../core-capacity/SKILL.md)의 "진단"·"보고 형식"·"일지"

## 인자

- 대상: `prod-ecs`(ECS 운영), `prod`(옛 EC2), `local`. 없으면 묻는다.
- C: 없으면 가장 최근 개선 일지(`../gatling-test/docs/capacity-log/`)에서 같은 Core commit·대수의 C를 가져와 보여 준다.
  그 C의 3분 확인이 FAIL이었거나 commit이 다르면 시작하지 않고 알린다.
- `prod-ecs`의 Core 대수: 없으면 C를 잰 대수.

## 단계

1. **준비.** 대상 파일의 준비를 한다. `prod-ecs`면 production.md "ECS 운영 → 자동 진행" 1~5단계(`core_count`는 인자의 대수)와 예열.
   끝: 예열에서 기술 실패와 비즈니스 거절이 0이었다.
2. **15분.** 새 회차로 C × 15분(`-Scenario 03-3 -DurationSeconds 900 -Label hold`).
   FAIL이면 C를 10% 낮춰 다시 15분.
3. **확정.** 15분이 PASS면 새 회차로 대기 20만 명이 다 들어올 때까지(`-DurationSeconds` = 200000 ÷ C, `-Label confirm`) 한 번.
   FAIL이면 C를 10% 낮춰 2단계부터.
4. **N.** 2·3이 모두 PASS한 C가 N이다. C를 10% 낮춰도 두 번 FAIL이면 멈추고 보고한다(후보가 흔들려 사람이 볼 일이다).

멈춤: `prod-ecs`는 production.md의 "멈추는 경우(이상)"만 멈춘다. `prod`(옛 EC2)는 15분 뒤와 확정 뒤에 멈추고 확인을 받는다.
환경은 끝나도 켠 채로 두고, 끄기는 사용자가 끄라고 할 때만 한다.

끝: N과 그 조건(commit, Core 대수와 서버 종류, 풀, 데이터량, 회차 좌석 수, 유지 시간)을 일지와 성능 변화 표에 적고,
core-capacity.md "내세울 숫자" 형식의 문장으로 보고했다. Queue를 켠 확인(core-capacity.md 9단계)은 아직 `scripts/capacity`에 없다.
다음 할 일로 보고한다.
