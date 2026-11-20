---
name: core-capacity
description: Core 수용량 부하 사다리를 돌리고, 문제가 나오면 멈춰서 근거·원인 후보·코드 위치·해결 선택지를 보고한다
disable-model-invocation: true
argument-hint: "[local|prod-ecs] [재측정|한계]"
---

# Core 수용량 측정

목적은 둘이다. Queue가 Core에 1초에 들여보낼 새 예매 사용자 수(입장률)를 찾는 것, 그리고 사용자가 병목을 직접 고치며 배우는 것.
그래서 역할이 나뉜다.

- **Claude**: 부하를 돌리고, 문제를 찾고, 근거·원인 후보·코드 위치·해결 선택지를 보고한다.
- **사용자**: 원인을 확인하고, 고칠지와 어떻게 고칠지 정하고, 직접 고친다.

Claude가 고치는 범위는 gatling-test의 측정 도구(시나리오, `scripts/capacity`, 판정)다. 고쳤으면 무엇이 왜 틀렸는지 보고에 쓴다.
Core 코드, migration·인덱스, DB 데이터, Core 설정(연결 풀·스레드 포함)은 보고 대상이다. 풀 크기를 바꿔 보는 실험도 사용자가 고른 뒤에 한다.
예외로 운영 측정 중 대형 회차 보충과 측정 계정 `loadtest_ro` 만들기·`GRANT`는 Claude가 한다([production.md](production.md) 머리말).

경로는 ticket 저장소 루트 기준이다. gatling-test는 형제 저장소 `../gatling-test`다.

원본 문서(여기에 옮기지 않는다):

- 측정 순서, 판정 기준, 입장률 계산: [core-capacity.md](../../../docs/core-capacity.md)
- 스크립트 사용법, 유효성(INVALID) 규칙, 측정 규칙(예열, 반복, 한 번에 하나만 바꾸기): `../gatling-test/scripts/capacity/README.md`
- 문제 목록(P-NNN), 성능 변화 표, 일지 틀: `../gatling-test/docs/capacity-log/README.md`
## 대상

- 인자가 없거나 `local`: [local.md](local.md)를 읽는다. localhost 실행은 이 스킬 호출로 승인된 것이다.
- `prod-ecs`이거나 대상이 localhost가 아니다: [production.md](production.md)를 따른다(`prod`라고 하면 `prod-ecs`로 본다. 옛 Core EC2는
  2026-11-19 종료). 켜기부터 Core 1·2·3대 측정과 보고까지 이어서 하고, 실행마다 승인을 받지 않으며 이상할 때만 멈춘다.
  이 모드에서는 아래 4단계의 "보고하면 멈추고 사용자의 결정을 기다린다"를 그 파일 "승인"의 멈춤 규칙이 대신한다.
  끝나도 환경은 켠 채로 두고, 끄기는 사용자가 끄라고 할 때만 한다(사용자 결정 2026-10-17·11-17).

## 단계

### 1. 어디까지 왔는지 본다

capacity-log README의 문제 목록, 가장 최근 일지, `../gatling-test/distributed-results-join/capacity/steps.md` 끝부분을 읽는다.

- 인자 `재측정`: 사용자가 코드를 고쳤다. 마지막 FAIL 부하부터 잰다.
- 인자 `한계`: 사용자가 마지막 FAIL을 고치지 않고 한계로 본다. 5단계로 간다.

끝: 시작할 부하, 결정 대기 중인 문제, 측정할 Core commit을 한 줄로 말했다.

### 2. 환경을 준비한다

대상 파일(local.md 또는 production.md)의 준비 절차를 따른다. 끝: 예열 실행에서 기술 실패와 비즈니스 거절이 0이었고, 그 숫자는 버렸다.

### 3. 사다리를 오른다

03-3(`-Scenario 03-3`, 인기 공연 오픈) 30초를 5 → 10 → 15 → 20 → 30 → 40 → 50 → 60 users/sec, 60 위로는 10씩
(70 → 80 → 90 → 100 …) 잰다(사용자 결정 2026-11-03·11-04, 원본은 core-capacity.md "측정 순서" 5단계). 실행마다 새 회차를 쓴다.
같은 Core commit·데이터 조건에서 이미 PASS한 부하는 건너뛴다. 판정은 `run-step.ps1`이 낸 verdict다.
03(단순 예매)은 지난 기록과 비교할 때만 쓴다. 숫자 N의 뜻과 03-3 판정은 [core-capacity.md](../../../docs/core-capacity.md)의 "내세울 숫자"·"03-3에서 다른 점"이다.

| verdict (종료 코드) | 다음 행동 |
| --- | --- |
| PASS (0) | 다음 부하 |
| FAIL (1) | 같은 부하를 새 회차로 한 번 더 잰다(**재현**). 결과와 상관없이 그 부하는 FAIL이다. 이어서 **진단 실행**을 한 번 하고 4단계로 간다 |
| INVALID (3) | 새 회차로 한 번 더 잰다. 이유가 비즈니스 거절이면 회차·데이터 문제라 측정 도구 탓으로 보지 않고, 거절 원인(`booking-results.csv`의 `errorCode`)을 확인한다. 그 밖의 이유로 또 INVALID면 측정 도구 문제다. 고칠 수 있으면 고치고 이유를 적은 뒤 그 부하부터 다시 잰다. 못 고치면 4단계로 간다 |
| ABORT (2) | 메시지대로 준비를 고친다. 회차가 이미 쓰였으면 다음 회차를 쓴다 |

끝: FAIL 또는 못 고친 INVALID가 나왔다. 고정 상한은 없다. run-step은 500 users/sec(`-MaxUsersPerSecond`)를 넘는 값을
거부하므로 거기까지 PASS하면 그 사실을 보고하고 멈춘다.

### 4. 진단하고 보고한다

아래 "진단"을 하고 "보고 형식"대로 보고한다. 보고 전에 일지를 쓴다. 보고하면 멈추고 사용자의 결정을 기다린다.

끝: 원인 후보마다 지지하는 근거, 반대 근거, 코드 위치가 있다. 확인하지 못한 가정은 "미확인"으로 표시했다.
문제마다 "어떻게 발견했나"와 "직접 보려면"이 있다.

### 5. 한계를 좁힌다

사용자가 FAIL을 한계로 보기로 하면, 마지막 PASS와 첫 FAIL 사이를 반씩 좁힌다. 차이가 2 이하이거나 마지막 PASS의
10% 이하가 되면 마지막 PASS가 후보값 C다.

이어서 **3분 확인**을 한 번 한다. 새 회차로 C × 3분(`-Scenario 03-3 -DurationSeconds 180 -Label check3m`).
30초 실행은 시간이 지나며 쌓이는 문제(주문 만료 처리 밀림 등, capacity-log P-032)를 거의 못 본다. 3분이면 그 문제가 판정에 드러나기
시작한다(사용자 결정 2026-11-17). FAIL이어도 C를 낮춰 다시 재지 않는다. "30초 C는 이 값, 3분은 못 버틴다"와 원인 후보를 보고한다.

15분·확정 실행은 이 스킬에서 하지 않는다. 고칠 만큼 고쳐 최대치에 이르렀다고 사용자가 판단하면 `/core-capacity-confirm`으로 한다
(사용자 결정 2026-11-17: 개선 중에는 30초 사다리 + 3분 확인, 장시간은 마지막에).

끝: C와 3분 확인 결과, 그 조건(commit, 풀, 데이터량, 회차 좌석 수)을 일지와 성능 변화 표에 적고 보고했다.

## 진단

목표는 "어느 API의 어느 부분이 왜 느린가"를 근거와 함께 말하는 것이다. FAIL 실행, 직전 PASS 실행, 진단 실행의 결과 폴더를 쓴다.

1. **어디가 먼저 느려졌나.** 직전 PASS와 FAIL의 `summary.json`을 나란히 놓는다. 요청별 Core p95/p99(`coreRequests`),
   Hikari active·pending 최대, Tomcat busy 최대, CPU 최대, 실행 전 주문 수.
   - 모든 요청이 함께 느려졌다 → 공용 자원(DB 연결, 요청 스레드, CPU, GC)부터 본다.
   - 한 요청만 느려졌다 → 그 요청의 코드와 쿼리부터 본다.
2. **전후 지표 차이.** `prometheus-before.txt`와 `prometheus-after.txt`의 `_sum`·`_count` 차이로 평균을 낸다.
   - `hikaricp_connections_usage_seconds`: 연결을 한 번 빌려 쥔 평균 시간. 쿼리 시간보다 훨씬 길면 트랜잭션이 DB 밖의 일을 감싸고 있다.
   - `hikaricp_connections_acquire_seconds`: 연결을 얻기까지 기다린 평균 시간.
   - `spring_data_repository_invocations_seconds`(`repository`, `method` 태그): 저장소 메서드별 호출 수와 평균. 호출 수를
     HTTP 요청 수로 나눠 요청 하나당 호출 수를 본다. 저장소 인터페이스를 거치지 않는 쿼리(직접 만든 `JPAQueryFactory` 등)는 여기 없다.
   - `jvm_gc_pause_seconds`: Core GC.
3. **스레드 덤프.** 진단 실행의 `thread-dump-<n>.txt`에서 요청 스레드가 어디서 기다리는지 센다(읽는 법은 대상 파일).
4. **로그.** 기술 실패가 있으면 Core 로그에서 그 시간대의 ERROR·WARN과 예외를 찾는다.
5. **코드.** 원인 후보마다 컨트롤러 → use case → 저장소·쿼리 → migration의 인덱스 순으로 읽어 위치를 찾는다.
   [query-performance-review](../query-performance-review/SKILL.md)의 Checks를 점검표로 쓴다.

이미 문제 목록에 있는 문제면 새 번호를 만들지 않고 그 번호에 이번 근거를 더한다.

## 보고 형식

쉬운 말 요약 2~3줄을 먼저 쓴다(무엇을 쟀고, 어디서 막혔고, 무엇을 정해야 하는지). 그다음 문제마다:

```markdown
### P-NNN 한 줄 제목 (예: 초당 30명에서 주문 생성이 DB 연결을 기다린다)

**증상**: 어느 부하에서, 어느 요청이, 직전 PASS보다 얼마나
**근거**: 수치·덤프 집계·로그. 결과 폴더 이름을 함께 쓴다
**원인 후보** (가능성 높은 순)
1. 원인 — `파일:줄` — 지지하는 근거 / 반대 근거·미확인
**어떻게 발견했나**: 어느 실행의 어느 파일·화면에서 무엇을 보고 이상하다고 알았는지, 그다음 무엇을 열어 원인까지 갔는지 순서대로
**직접 보려면**
1. 열 것(파일 경로·화면·명령) → 찾을 것(Ctrl+F 단어, 차트 이름, 줄) → 보일 값 → 그 값의 뜻
**해결 선택지**
- 선택지 — 장점 / 단점 / 다시 잴 때 기대하는 변화
**다음 실행**: 사용자가 고르면 무엇을 어떤 조건으로 다시 잴지
```

"직접 보려면"은 AI 없이 사람이 하는 방법으로 쓴다: 파일을 열어 검색하고, 리포트를 브라우저로 보고, `docker`·`psql`·`redis-cli` 같은 표준 명령을 친다.
전용 스크립트는 만들지 않는다. 계산이 필요하면 식과 숫자를 그대로 보여 준다(예: 연결 대기 `hikaricp_connections_acquire_seconds_sum` after 30777.6 − before 22028.9 = 8748.7초, `_count` 423,368 − 303,324 = 120,044번, 나누면 72.9ms).
사용자가 실제 디버깅을 연습하려는 것이 목적이다(사용자 결정 2026-10-14).

자주 보는 곳(경로는 `../gatling-test/distributed-results-join/capacity/<결과 폴더>/`):

| 무엇 | 어디서 |
| --- | --- |
| 사용자가 겪은 응답 시간 | 결과 폴더의 summary.md, Gatling 리포트 `coreadmissioncapacitysimulation-*/index.html`의 "Response Time Percentiles over Time" |
| 초마다 연결·스레드·CPU | `core-metrics.tsv`(엑셀로 연다). `hikari_pending` > 0이면 연결 줄, `tomcat_busy` 200이면 요청 스레드가 다 찼다. 포화 구간 값은 늦거나 빠지니 포화 여부는 Datadog으로 본다([production.md](production.md) "포화 판단") |
| 구간 평균(연결 사용·대기, 저장소 메서드) | `prometheus-before.txt`와 `-after.txt`에서 지표 이름을 검색해 `_sum`·`_count`를 after − before로 뺀다 |
| 스레드가 무엇을 기다리나 | 진단 실행의 `thread-dump-<n>.txt`. `HikariPool.getConnection`(연결 대기), `org.redisson`(Redis) 등을 검색해 세고, 바로 아래 `com.ticket` 줄이 코드 위치다 |
| Redis | 결과 폴더의 `redis/` 전후 INFO, `docker exec ticket-redis redis-cli SLOWLOG GET 10` |
| 실행 중 지금 상태 | `docker stats --no-stream`, `docker exec ticket-postgres psql -U ticket -d ticket -c "select state, wait_event_type, count(*) from pg_stat_activity group by 1,2"` |
코드 위치는 처음부터 알려준다(사용자 결정 2026-10-02). 해결은 선택지와 장단점으로 말하고, 고치는 코드는 사용자가 쓴다.
P-NNN은 문제 목록의 다음 번호다. 목록에 "결정 대기"로 올린다.

## 일지

`../gatling-test/docs/capacity-log/YYYY-MM-DD-주제.md`에 날마다 하나 쓴다. 틀은 capacity-log README에 있다.

- 실행 표는 steps.md의 줄을 옮긴다. 예열·재현·진단 실행도 빼지 않는다.
- 틀린 가설과 버린 실행도 이유와 함께 남긴다.
- 문제마다 보고의 "어떻게 발견했나"와 "직접 보려면"을 그대로 옮긴다.
- 같은 조건으로 고치기 전과 후를 쟀으면 README의 성능 변화 표를 고친다.
