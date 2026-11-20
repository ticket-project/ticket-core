# 운영 측정

대상은 운영 Core(`https://oneticket.site`, AWS EC2 한 대, 컨테이너 `ticket-be`)와 운영 PostgreSQL(AWS RDS)이다.
ECS로 켠 환경을 잴 때는 아래 "ECS 운영(`-Ecs`)"이 준비·실행 명령을 바꾼다. 나머지(승인, 실행 사이, 진단, 정리)는 같다.
Queue 입장률 C는 여기서 정한다. 순서와 끝난 기준은 [core-capacity.md](../../../docs/core-capacity.md)의 "측정 순서" 1~10단계가 원본이다.

운영은 실제 서비스라서 로컬과 세 가지가 다르다.

- **측정을 시작할 때 대상과 부하를 보여 준다.** 아래 "승인".
- **운영 DB에 쓰는 일과 운영 서버 설정 변경은 사용자가 한다.** 데이터 적재·정리, nginx·compose 변경이 여기에 든다. Claude는 명령과
  SQL 초안을 준비해 보여 준다. 운영 호스트에서 읽기만 하는 준비(지표 터널, JWT secret, 회원 ID, 실행 전 점검)는
  `run-step.ps1 -Prod`가 한다(사용자 결정 2026-10-17). 스크립트는 비밀값을 메모리에서만 쓰고 화면·파일·명령행·Claude 출력에 남기지 않는다.
  JWT secret은 이 PC 프로세스 메모리로만 받고, DB 비밀번호는 운영 호스트 안에서 `ticket-be` 환경 변수 → psql 컨테이너로만 넘긴다.
- **원인은 Datadog으로 찾는다.** 운영 이미지에는 `jcmd`가 없다. SQL 로그(p6spy)는 `DECORATOR_DATASOURCE_ENABLED=true`로
  켤 수 있지만 운영 compose를 바꾸고 Core를 재시작해야 하므로 사용자가 정한다.

## 승인

운영에 실사용자가 없으므로 실행마다 승인을 받지 않는다(사용자 결정 2026-10-17). 측정을 시작할 때 아래를 한 블록으로
보여 주고, **한 단계 안의 실행**(예열 반복, 사다리의 각 부하와 재현·진단, 좁히기)은 이어서 진행한다. 실사용자가 생기면 실행마다
사용자의 "예"를 받는 방식으로 되돌린다.

**옛 EC2(`-Prod`만) 측정은 단계가 끝날 때마다 멈추고 사용자의 확인을 받는다**(사용자 결정 2026-11-04). ECS 측정(`prod-ecs`)은 아래 "ECS 운영"의 자동 진행을 따른다(2026-11-17). 옛 EC2에서 멈추는 곳과 보여 줄 것:

| 멈추는 곳 | 보여 줄 것 | 사용자가 정할 것 |
| --- | --- | --- |
| 준비(`-CheckOnly`·회차 보충) 뒤 | Core commit, 남은 회차, 회원 수, 보충 여부 | 시작할지 |
| 예열 뒤 | 예열 횟수, 실행마다 JIT·사용자당 CPU | 사다리로 갈지 |
| 사다리(재현·진단 포함) 뒤 | 부하별 판정, 후보 C, 첫 FAIL의 원인 후보 | 좁혀 3분 확인을 할지, 고칠지 |
| 3분 확인 뒤 | 3분 판정, 쌓이는 문제(만료 처리 지연 등) | 고칠지, 최대치로 보고 확정 스킬로 갈지 |
| 15분 실행 뒤(`/core-capacity-confirm`) | 1분 구간 응답, 중복 판매, 자동 중단 여부 | 확정 실행으로 갈지, C를 10% 낮출지 |
| 확정 실행 뒤(`/core-capacity-confirm`) | N과 내세울 문장 | 확정할지 |
실행 사이에 Core가 원래대로 돌아오지 않으면(아래 "실행 사이") 다음 실행을 하지 않고 보고한다.

```text
대상 URL / 시나리오 / 부하(users/sec × 초) / 예상 사용자 수 / 회차 ID / 부하 발생기 / 예상 끝 시각
```

## 실행 명령

Claude는 ticket 저장소 루트에서 아래 꼴 그대로 실행한다. `ticket/.claude/settings.json`의 허용 규칙이 이 앞부분과 맞아야 한다.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File ..\gatling-test\scripts\capacity\run-step.ps1 -Prod -LoadHost ubuntu@<부하 발생기 IP> -Scenario 03-3 -UsersPerSecond <N> -Label <ladder|warmup|repro|diag|hold|confirm> -PerformanceId <회차>
```

- 장시간 실행은 `-DurationSeconds 900`(hold), `-DurationSeconds <200000 ÷ N>`(confirm)을 더한다. 2분 넘는 실행은 요청 스레드가
  30초 연달아 꽉 차면 run-step이 원격 Gatling을 `pkill`로 멈추고 FAIL(aborted)로 끝낸다. 이 원격 중단은 2026-11-04 로컬에서만 확인했다.
- 03-3은 실행 직전·직후 운영 DB에 한 번씩 묻는다(주문 ID 최댓값, 이번 실행이 만든 주문의 중복 판매). ID 범위로만 읽어 주문 전체를 훑지 않는다.
- 03-3은 사용자마다 WebSocket을 열어 두고 1~6초 머물러 동시 접속이 수백~천 명이다. 밀린 사용자가 1,000명을 넘으면 nginx FD(capacity-log P-023)가
  Core보다 먼저 막힐 수 있다(추정).

- 운영 Core·DB는 사양이 낮다. 부하 말고 점검으로 운영을 건드리는 일은 최소로 한다(사용자 결정 2026-10-19, capacity-log P-020).
- `-CheckOnly`는 준비와 점검만 하고 부하를 보내지 않는다(`-LoadHost` 없어도 됨). 측정을 시작할 때 한 번 돌려 다음 회차를 받는다.
- 사다리·재현·진단은 그 회차부터 1씩 올려 `-PerformanceId`로 넘긴다. 그러면 실행마다 운영 DB에 묻지 않는다.
  비우면 마지막 부하 주문의 회차 + 1을 운영 DB에 한 번 묻는다(주문을 PK 역순으로 읽다 첫 부하 주문에서 멈춘다).
- 자동 모드 권한 분류기는 Claude의 운영 호스트 SSH를 "Production Reads"로 막는다(2026-10-17). 허용 규칙이 있어도 막히면
  사용자가 그 세션을 기본(매번 확인) 모드로 바꾸고 실행마다 승인한다.

`-Prod`가 하는 일(`../gatling-test/scripts/capacity/prod-target.ps1`):

1. 운영 호스트(`ubuntu@oneticket.site`)에 SSH로 들어가 Core 이미지 태그(commit), 컨테이너 IP, `free -m`을 읽는다.
   `-CheckOnly`일 때만 DB 규모(통계 추정치), `max_connections`, 대형 회차 수, nginx·compose·`docker stats`를 더 읽는다.
   결과는 결과 폴더 `server-conditions.txt`에 남긴다.
2. 빈 로컬 포트에서 `ticket-be:8080`으로 SSH 터널을 열어 health·prometheus를 읽고, 지표를 다 읽으면 닫는다.
   전체 prometheus는 실행 전후 한 번씩만 받고, 1초 수집·회복 대기는 `includedNames`로 거른 지표 6개만 받는다.
3. `ticket-be`의 `JWT_SECRET`을 메모리로 받아 토큰을 만든다. 사용자 환경 변수는 필요 없다.
4. `../gatling-test/scripts/core-capacity/member-ids.txt`(git 미추적)가 없으면 운영 DB에서 부하 회원 ID를 받아 만든다.
5. 앞 실행의 부하가 빠질 때까지 기다린다(아래 "실행 사이").
6. 조건(commit, Core 기동 시간, DB 규모, 회차)을 `prod-conditions.json`에 남긴다.

키는 운영 호스트와 부하 발생기가 같은 `ticket-test-key-01.pem`이다. `-KeyPath`를 비우면 `~/.ssh/`부터 찾고, 권한을 좁힌 사본을 쓴다.

## 준비

측정을 시작할 때마다 한다. Core EC2와 부하 발생기 EC2는 평소 꺼 두고 측정할 때만 켠다(사용자 결정 2026-10-17).
항목마다 결과를 일지 "조건"에 적는다.

1. **EC2 시작.** 사용자가 AWS 콘솔(서울 ap-northeast-2)에서 Core EC2(`i-09739eeb559db0d1d`)와 부하 발생기 EC2(`ticket-load-test`)를
   켠다. 부하 발생기 퍼블릭 IP는 켤 때마다 바뀐다. `/core-capacity prod <IP>`처럼 인자로 받고, 없으면 사용자에게 묻는다.
   IP는 파일이나 스크립트 기본값에 두지 않고 그 세션에서만 쓴다. Core는 도메인으로 접속하므로 IP가 필요 없다.
   RDS(`ticket-core-db`)도 꺼져 있으면 켠다. 관측 설정(RDS 파라미터 그룹·Agent 호스트 이름·postgres·nginx 수집)을 아직 안 바꿨으면
   [next-start-runbook.md](../../../ops/datadog/next-start-runbook.md)의 "한 번만"을 먼저 한다(첫 1회).
2. **관측 확인.** 같은 문서의 "매번 · 측정 전"대로 Datadog 대시보드 `[loadtest] 부하 테스트 한 화면`에서 호스트 `ticket-core-prod`·`loadgen-1`과
   RDS가 보이는지, RDS CPU 크레딧(`aws.rds.cpucredit_balance`)이 얼마인지 보고 일지 "조건"에 적는다.
3. **점검.** `-Prod -CheckOnly`를 돌린다. 출력과 `prod-conditions.json`·`server-conditions.txt`를 일지 "조건"에 옮긴다.
   - commit이 측정할 commit과 다르면 사용자가 배포한다(ticket에서 `gh run list --workflow deploy.yml --limit 5`).
     Datadog span의 `git.commit.sha`는 5월 commit `7b71a992`로 고정돼 있어 대조에 쓰지 않는다(2026-10-17 확인).
   - 회원이 모자라거나 다음 회차가 없으면(대형 회차를 다 썼으면) 사용자가 아래 "데이터"대로 적재한다.
4. **예열.** Core EC2를 새로 켜면 JVM이 차갑다(`coreUptimeSeconds`가 짧다). 첫 실행은 `-Label warmup -UsersPerSecond 5`로 하고
   판정에 쓰지 않는다. 같은 Core 기동 안에서는 한 번이면 된다.
5. **Smoke.** 처음 측정하거나 데이터·시나리오를 바꾼 뒤에는 1 users/sec × 5초를 먼저 돌린다(core-capacity.md 4단계).

**데이터**(core-capacity.md 3단계)는 운영 DB 쓰기라 사용자가 한다. [seed README](../../../seed/README.md)의 "운영 규모를 가정한 적재"
명령을 실행한다. 넣기 전에 RDS 남은 용량을, 넣은 뒤에는 통계 갱신(`ANALYZE orders, order_seats, members`)을 확인한다.
2026-10-17 기준 회원 100만, 주문 약 501만, 대형 회차 45개(그날 001~013 사용)다.

**앞단 상한**(core-capacity.md 2단계)은 점검이 남긴 `server-conditions.txt`와 run-step이 prometheus에서 읽는 Hikari·Tomcat 최대로 본다.
2026-10-17 확인: 호스트는 2 vCPU(물리 1코어)·메모리 1.9GB이고 Redis·nginx·FE·certbot·Datadog Agent가 함께 돈다.
Core JVM은 `-Xmx` 없이 기본 힙(약 478MiB), Hikari 10, Tomcat 200, Datadog 트레이서 켜짐. nginx는 `limit_req`·`limit_conn` 없음,
`worker_connections 1024`, gzip 켜짐. RDS `max_connections` 79.

## 다른 PC에서 준비

한 번만 한다.

1. `ticket`과 `gatling-test`를 같은 상위 폴더에 clone한다(`ticket-workspace/ticket`, `ticket-workspace/gatling-test`).
2. `ticket-test-key-01.pem`을 `~/.ssh/`에 둔다.
3. JDK 21 이상을 설치한다. 토큰·피더 생성은 이 PC의 Gradle이 한다.
4. Claude를 ticket 저장소에서 띄우고 `/core-capacity prod <부하 발생기 IP>`를 실행한다. 이후는 "준비" 1~5와 같다.

## ECS 운영(`-Ecs`)

ECS 환경([ops/terraform](../../../ops/terraform/README.md))의 Core는 비공개 서브넷의 태스크라 SSH로 들어갈 서버가 없다. `-Ecs`를 붙이면
`run-step.ps1`이 이 PC에서 AWS API로 Core 태스크·비밀값을 읽고, Core 지표와 DB는 misc 서버를 거치는 SSM 포트 포워딩으로 읽는다.
판정·결과 형식은 같다. 설계와 고르지 않은 안은 gatling-test의 "ECS 운영 Core 수용량 측정 준비 설계(2026-11-17)" 문서(docs/superpowers/specs)에 있다.

- DB는 읽기 전용 측정 계정 `loadtest_ro`로 읽는다(측정 도구의 DB 조회는 모두 읽기다). 비밀번호는 SecureString `/ticket/prod/loadtest/DB_PASSWORD`.
- JWT secret은 `/ticket/prod/shared/JWT_SECRET`에서 메모리로만 받는다.
- 지표 통로 프로세스가 죽어 지표를 못 읽으면 FAIL이 아니라 INVALID(`tunnel closed`)로 끝난다. 새 회차로 다시 잰다.

### 자동 진행 (`/core-capacity prod-ecs`, 사용자 결정 2026-11-17)

스킬 호출 한 번으로 아래를 끝까지 진행한다. 사람이 줄 값은 없다(부하 발생기 IP도 Terraform 출력에서 읽는다).
**이상할 때만 멈추고**, 끝나거나 멈추면 **환경을 켠 채로** 결과를 보고한다. 끄기(`terraform apply -var on=false`)는 사용자가 끄라고 할 때만 한다.
보고에는 켠 시각·켜 둔 시간·시간당 요금(추정)과 끄는 명령을 적는다.

명령은 모두 ticket `ops/terraform`(최신 master) 또는 ticket 저장소 루트에서 실행한다.

1. **켜기.** `terraform apply -auto-approve -input=false -var on=true -var core_count=<N> -var loadgen_count=1`(15~20분).
   NAT·ALB·Redis·RDS·서비스·Cloudflare DNS(`dns.tf`)·부하 발생기 한 대가 함께 켜진다. 이미 켜져 있으면 바뀐 것만 맞춘다.
2. **떴는지 확인.** `aws ecs wait services-stable --cluster ticket --services ticket-be`, 대상 그룹 `ticket-core-tg` 대상이 모두 healthy,
   `nslookup oneticket.site`가 ALB를 가리킴, misc 서버가 `aws ssm describe-instance-information`에 `Online`,
   부하 발생기 IP = `terraform output -json loadgen_ips`의 첫 값, `ssh ubuntu@<IP> true`가 됨.
3. **측정 계정.** `/ticket/prod/loadtest/DB_PASSWORD`가 없으면 Claude가 만든다(사용자 결정 2026-11-17). 있으면 아래 `GRANT`만 다시 실행해
   권한을 맞춘다(권한이 늘어난 뒤 이미 만든 계정에도 반영되게. `GRANT`는 여러 번 실행해도 같다).
   misc 서버로 RDS 5432를 SSM 포트 포워딩하고, 앱 계정(`/ticket/prod/core/SPRING_DATASOURCE_PASSWORD`)으로 붙어 아래를 실행한다.
   비밀번호는 무작위로 만들어 메모리·표준 입력으로만 넘기고 화면·명령행·파일에 남기지 않는다. 같은 값을 SecureString으로 저장한다.

   ```sql
   CREATE ROLE loadtest_ro LOGIN PASSWORD '<무작위>';
   GRANT CONNECT ON DATABASE ticket_core_db TO loadtest_ro;
   GRANT USAGE ON SCHEMA public TO loadtest_ro;
   GRANT SELECT ON members, orders, order_seats, performances, booking_performance_sales_policies TO loadtest_ro;
   ```

4. **15초 멈춤 확인.** `role=measure` 서버에 `aws ssm send-command`(AWS-RunShellScript)로 무부하 `top -b -d 1 -n 60`을 돌려
   `dockerd`·`containerd`가 15초 간격으로 튀는지 본다(E-12-4). 튀면 멈춘다.
5. **점검.** `run-step.ps1 -Prod -Ecs -CheckOnly`. 회차가 모자라면 보충한다(위 "준비" 3).
6. **측정.** Core 대수를 D3-3 순서로 바꾸며 SKILL.md 2~5단계를 이어서 한다.
   1. `core_count=1`: 예열 → 사다리 → 첫 FAIL 재현·진단 → 좁히기로 후보 C1 → C1 × 3분 확인.
   2. `core_count=2`로 1번의 apply를 다시 하고 2를 확인 → 사다리 → C2 → 3분 확인. 확장 곡선 C2 ≥ C1 × 1.7을 본다(D0-1).
   3. `core_count=3`으로 같은 방법 → C3.
   15분·확정은 여기서 하지 않는다. 최대치에 이르렀다고 사용자가 정하면 `/core-capacity-confirm`으로 한다(2026-11-17).
7. **보고.** 일지(capacity-log)를 쓰고 대수별 C와 3분 확인 결과, 각 첫 FAIL의 원인, 켜 둔 시간을 보고한다. 환경은 켠 채로 둔다.

**멈추는 경우(이상)**: 아래가 나오면 그 자리에서 다음 실행을 하지 않고 근거·원인 후보·선택지를 보고한다. 환경은 켠 채로 둔다.

| 이상 | 왜 멈추나 |
| --- | --- |
| 중복 판매 1건 이상 | 판매 정확성 문제라 숫자보다 먼저 볼 일이다 |
| 같은 부하에서 INVALID가 두 번(비즈니스 거절 제외) | 측정 도구나 환경 문제라 숫자를 믿을 수 없다 |
| 실행 사이에 Core가 원래대로 돌아오지 않음(아래 "실행 사이") | 다음 실행이 앞 실행의 영향을 받는다 |
| 첫 FAIL의 원인이 Core CPU 포화가 아님(오류 응답, DB·Redis 대기, 멈춤 등) | 한계가 아니라 고칠 병목일 수 있어 사용자가 정한다(SKILL.md의 역할 분담) |
| 켜기·확인(1~5)이 실패 | 환경이 측정 조건과 다르다 |

첫 FAIL의 원인이 Core CPU 포화(사용자당 CPU가 앞 부하와 비슷하고 아래 "포화 판단"에서 포화)면 그 값을 한계로 보고 멈추지 않고 좁히기로 간다.
포화가 아니면(짧은 멈춤) 한계로 치지 않고 재현으로 가른다.

**포화 판단**은 Datadog 컨테이너 지표로 한다. `core-metrics.tsv`·`summary.json`의 `processCpuMax`는 Core 안의 actuator를 긁어서,
요청 스레드가 다 찬 포화 구간에는 늦은 값·`TIMEOUT`을 남긴다(gatling P-046). 포화 전 구간에만 쓴다.

- 창: `summary.json`의 `client.injectionWindowUtc`(첫 입장~마지막 입장). 표본은 15초마다 찍히고 시각 T의 값은 T 앞 15초를 덮으므로
  T가 `시작+12초 ~ 끝+12초`인 표본을 평균한다(30초 실행이면 2~3개).
- CPU 대기: `avg:container.cpu.partial_stall{ecs_container_name:ticket-be} by {host}`(ns/초, 1e7로 나누면 %). 가장 바쁜 태스크 값으로 본다.
- CPU 사용: `avg:container.cpu.usage{ecs_container_name:ticket-be} by {host}`(나노코어, 1e9로 나누면 코어. 서버는 2 vCPU).
- 판정: CPU 대기 70% 이상이면 **포화**, 40% 미만이면 **포화 아님**(짧은 멈춤), 그 사이는 **애매**해 재현·3분 실행으로 가른다.
  근거는 11-17~19 30초 실행의 FAIL 24개다. 포화 16개는 CPU 대기 71~95%·CPU 1.44~1.75코어, 포화 아님 4개는 28~37%, 애매 4개는 52~69%였다(gatling P-053).
- 직접 보려면: Datadog Metrics Explorer에 위 두 쿼리를 넣고 시간을 실행 창(+15초)으로 맞춘다.

**끄기**(사용자 지시 때): `terraform apply -auto-approve -input=false -var on=false`. DNS가 원래 A 레코드로 돌아가고 부하 발생기도 꺼진다.
30분 뒤에도 ECS 서버가 남으면 [ops/terraform README](../../../ops/terraform/README.md)대로 직접 끈다.

## 부하 발생기

운영에서는 Gatling을 이 PC가 아니라 EC2에서 돌린다(사용자 결정 2026-10-17). 처음 정한 이유는 네트워크였다. 좌석 상태 응답은
회차의 좌석 전체를 담아 15,000석이면 압축 없이 약 1MB였고, 초당 50명이면 내려받기만 약 400Mbps였다.
그 뒤 응답 압축(capacity-log P-010, 78KB)과 03의 점유 좌석 API(P-011)로 이 이유는 대부분 사라졌다. 그래도 EC2에서 돌리면
이 PC의 회선과 Windows 임시 포트(P-012)가 결과에 섞이지 않는다.

`-LoadHost`로 받은 EC2 한 대에서 Gatling만 SSH로 돌린다. 토큰·피더 생성, 회차 검사, 지표 수집, 판정은 이 PC에서 한다.
판정 규칙이 한 곳에 남는다. 토큰은 이 PC에서 만들어 파일로 보내므로 EC2에는 JWT secret이 가지 않는다. 실행이 끝나면 EC2의
토큰 폴더를 지운다. Java 21이 없으면 설치한다(디스크에 남는다). 한 대로 모자라면(부하 발생기 GC나 입장 흔들림으로 INVALID)
그때 노드를 늘린다. 부하 발생기는 `ticket-load-test` 이름의 c6i.xlarge(4 vCPU·7.6GB) 세 대이고 지금은 한 대만 쓴다(2026-10-17).
03-3도 한 대로 시작한다(사용자 결정 2026-11-04). 03-3은 사용자마다 WebSocket을 열어 두고 몇 초씩 머물러 한 대가 동시에 붙잡는 연결이
03보다 훨씬 많다. 부하 발생기 탓의 INVALID가 나오면 세 대로 늘린다. run-step은 아직 `-LoadHost` 하나만 받아 늘리려면 고쳐야 한다.

`run-distributed-booking.ps1`은 EC2 노드에 Gatling을 나눠 돌리지만 Core 쪽 숫자 판정과 INVALID 검사가 없어 수용량 측정에는 쓰지 않는다.

## 실행 사이

30초 실행이라 중간에 끊지 않는다. `-Prod`는 실행 전에 Core가 원래대로 돌아왔는지 5초 간격으로 최대 3분 기다린다.
health UP, Hikari pending 0, 바쁜 요청 스레드 5개 이하. 돌아오지 않으면 중단(2)으로 끝난다. 그러면 다음 실행을 하지 않고
보고한다. 5xx와 executor 적체는 [operations.md](../../../docs/operations.md)의 "Core 용량 관측"으로 따로 본다.

## 진단

`run-step.ps1` 결과(`summary.json`, `core-metrics.tsv`, prometheus 전후)는 로컬과 같게 본다. 그 밖에는 다음을 쓴다.

- **Datadog APM.** 서비스는 `ticket-be`(이름은 바꾸지 않는다), `env:prod`, 사이트는 us5다. span은 표본이다. 요청별 시간 분포는
  run-step의 Core 히스토그램으로 본다. span은 실행 시간대의 느린 요청을 골라, 하위 span(DB 쿼리, Redis)이 어디서 길어졌는지 보는 데 쓴다.
  한 실행만 찾기: `service:ticket-be env:prod @load_test.run_id:<runId>`(runId는 `summary.json`의 `runId`). 로그는 그 span의 trace에서 연다.
  span 시간은 DB·연결·CPU 차례 기다림이 섞여 CPU 순위로 쓰지 않는다(2026-11-18 운영에서 같은 구간 Core CPU의 약 다섯 배).
- **Datadog 프로파일러(ECS).** Core 태스크 정의가 CPU 표본과 메모리 할당만 켠다([operations.md](../../../docs/operations.md#core-용량-관측)).
  어느 코드가 CPU를 쓰는지는 Profiler 화면의 CPU 플레임 그래프, API별로는 엔드포인트 보기, 사용자당 할당은 할당 플레임 그래프로 본다.
  요청 안의 단계별 CPU(숫자로 남길 값)는 [profile-breakdown.md](profile-breakdown.md)의 절차로 API에서 읽는다.
  실행 조건(`server-conditions.txt`)에 `DD_PROFILING_*` 값이 남는다. 켠 실행과 끈 실행의 숫자는 섞어 비교하지 않는다.
  수용량 측정은 프로파일러를 켠 채로 한다. 켜면 같은 부하에서 사용자당 CPU가 약 10% 늘지만(gatling P-041), "측정은 끈 채로"
  규칙은 지웠다(사용자 결정 2026-11-19).
- **호스트.** Core는 `ticket-core-prod`, 부하 발생기는 `loadgen-1`이다. Datadog은 10~15초 단위라 1초 단위 멈춤은 사용자가 Core EC2에서
  `top -b -d 1`로 본다. 15초마다 튀던 CPU(Agent의 docker 수집, 2026-11-10)는 꺼 두었다. 다시 보이면 그 마운트부터 확인한다.
- **RDS.** 느린 SQL(100ms 넘음)·`auto_explain` 계획(200ms 넘음)·락 대기 로그는 Datadog Logs `source:postgresql` 또는 CloudWatch Logs
  `/aws/rds/instance/ticket-core-db/postgresql`. 대기 종류·상위 SQL은 Performance Insights에서 보고, **7일이 지나면 사라지므로** 측정 뒤
  7일 안에 캡처해 일지에 붙인다. db.t4g.micro는 크레딧 방식이라 사다리 중 CPU가 한계처럼 보이면 크레딧 잔고부터 본다.
- **스레드 덤프.** 운영 이미지는 JRE(`eclipse-temurin:25-jre-alpine`)라 `jcmd`가 없다. 필요하면 사용자가 서버에서
  `docker exec ticket-be kill -3 1`을 막힌 동안 2~3번 실행한다. 덤프는 컨테이너 로그에 남는다. 읽는 법은 local.md와 같다.
  운영 요청 스레드 이름도 `http-nio-8080-exec-`다.
- **DB 대기.** [operations.md](../../../docs/operations.md)의 `pg_stat_activity` 쿼리를 관측 전용 계정으로 사용자가 실행한다.

## 정리

- 측정 중에는 데이터를 지우지 않는다. 실행마다 새 회차를 쓰므로 필요 없다.
- 측정이 끝나면 남는 것: 부하 회차의 주문, 배경 주문(`created_by = 'LOAD_TEST_BACKGROUND'`), 부하 회원. seed에는 지우는 기능이
  없다. 지울지와 SQL은 사용자와 정한다. Claude는 SQL 초안을 쓰고, 실행은 사용자가 한다.
- Redis의 선택(5분)과 선점(600초)은 저절로 풀린다. PENDING 주문은 만료 worker가 처리한다. Core EC2를 끄면 Redis도 비워진다.
- 측정이 끝나면 사용자가 Core EC2, 부하 발생기 EC2, RDS를 끈다. RDS는 7일 뒤 AWS가 자동으로 켠다
  ([next-start-runbook.md](../../../ops/datadog/next-start-runbook.md)의 "끝나면").

## 정한 것 (2026-10-17)

- 측정 시간대: 측정하는 날 사용자가 정한다.
- Core EC2·부하 발생기 EC2: 평소 꺼 두고 측정할 때만 켠다.
- 운영 호스트 읽기 준비(터널, JWT secret, 회원 ID, 점검): `run-step.ps1 -Prod`가 한다.
- 원격 부하 발생기: `run-step.ps1`의 SSH 원격 실행. IP는 인자로 받는다.
- 측정을 끝낸 뒤 데이터: 남겨 둔다. 고친 뒤 같은 데이터 조건으로 다시 재기 위해서다. RDS 저장 용량은 계속 차지한다.
