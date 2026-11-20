# 운영 측정

대상은 ECS 운영 환경([ops/terraform](../../../ops/terraform/README.md))이다. 앞단은 ALB(켜면 `https://oneticket.site`가 ALB를 가리킨다),
Core는 비공개 서브넷의 ECS 태스크(`ticket-be`), Redis는 ElastiCache Valkey, DB는 RDS PostgreSQL `ticket_core_db`다.
옛 Core EC2(SSH·nginx·compose, `-Prod`만 쓰던 측정)는 2026-11-19에 종료했다. 그 절차는 이 파일의 git 기록에 있다.
Queue 입장률 C는 여기서 정한다. 순서와 끝난 기준은 [core-capacity.md](../../../docs/core-capacity.md)의 "측정 순서" 1~10단계가 원본이다.

운영은 실제 서비스라서 로컬과 다르다.

- **Core 코드·설정과 운영 데이터 정리는 사용자가 한다.** 운영 DB 쓰기 중 둘만 Claude가 한다: 측정 중 대형 회차 보충
  (`seedProd`, 사용자 결정 2026-10-22, 아래 "데이터"), 측정 계정 `loadtest_ro` 만들기와 `GRANT`(사용자 결정 2026-11-17, "준비" 3).
- **환경은 Claude가 켜고, 끄기는 사용자가 끄라고 할 때만 한다.** 아래 "승인"·"정리".
- **비밀값은 메모리로만 쓴다.** JWT secret과 DB 비밀번호는 SSM에서 이 PC 프로세스 메모리로 받고 화면·파일·명령행·Claude 출력에 남기지 않는다.
- **원인은 Datadog으로 찾는다.** 운영 이미지는 JRE라 `jcmd`가 없고, Core 태스크에 ECS Exec이 켜져 있지 않아 컨테이너에 들어갈 수 없다.

## 승인

운영에 실사용자가 없으므로 실행마다 승인을 받지 않는다(사용자 결정 2026-10-17). 측정을 시작할 때 아래를 한 블록으로 보여 주고
끝까지 이어서 한다. 실사용자가 생기면 실행마다 사용자의 "예"를 받는 방식으로 되돌린다.

```text
대상 URL / Core 대수 / 시나리오 / 부하(users/sec × 초) / 예상 사용자 수 / 회차 ID / 부하 발생기 / 예상 끝 시각
```

**이상할 때만 멈춘다**(사용자 결정 2026-11-17). 아래가 나오면 그 자리에서 다음 실행을 하지 않고 근거·원인 후보·선택지를 보고한다.

| 이상 | 왜 멈추나 |
| --- | --- |
| 중복 판매 1건 이상 | 판매 정확성 문제라 숫자보다 먼저 볼 일이다 |
| 같은 부하에서 INVALID가 두 번(비즈니스 거절 제외) | 측정 도구나 환경 문제라 숫자를 믿을 수 없다 |
| 실행 사이에 Core가 원래대로 돌아오지 않음(아래 "실행 사이") | 다음 실행이 앞 실행의 영향을 받는다 |
| 첫 FAIL의 원인이 Core CPU 포화가 아님(오류 응답, DB·Redis 대기, 멈춤 등) | 한계가 아니라 고칠 병목일 수 있어 사용자가 정한다(SKILL.md의 역할 분담) |
| 준비 1~5가 실패 | 환경이 측정 조건과 다르다 |

첫 FAIL의 원인이 Core CPU 포화(사용자당 CPU가 앞 부하와 비슷하고 아래 "포화 판단"에서 포화)면 그 값을 한계로 보고 좁히기로 간다.
포화가 아니면(짧은 멈춤) 한계로 치지 않고 재현으로 가른다.
끝나거나 멈춰도 **환경은 켠 채로** 보고한다. 보고에는 켠 시각, 켜 둔 시간, 시간당 요금(추정), 끄는 명령을 적는다.

## 실행 명령

Claude는 ticket 저장소 루트에서 아래 꼴 그대로 실행한다. `.claude/settings.json`의 허용 규칙이 이 앞부분과 맞아야 한다.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File ..\gatling-test\scripts\capacity\run-step.ps1 -Prod -Ecs -LoadHost ubuntu@<부하 발생기 IP> -Scenario 03-3 -UsersPerSecond <N> -Label <warmup|ladder|repro|diag|check3m|hold|confirm> -PerformanceId <회차>
```

- `-Ecs`면 이 PC가 AWS API로 Core 태스크(IP, 태스크 정의, commit)와 SSM 비밀값을 읽고, Core 지표와 DB는 misc 서버를 거치는
  SSM 포트 포워딩으로 읽는다(이 PC에 AWS CLI·psql 필요). 설계는 `../gatling-test/docs/superpowers/specs/2026-11-17-ecs-capacity-target-design.md`.
- DB는 읽기 전용 `loadtest_ro`(SecureString `/ticket/prod/loadtest/DB_PASSWORD`)로만 읽는다. JWT secret은 `/ticket/prod/shared/JWT_SECRET`이다.
  회원 ID 파일(`../gatling-test/scripts/core-capacity/member-ids.txt`, git 미추적)이 없거나 모자라면 운영 DB에서 받아 만든다.
- `-CheckOnly`는 준비와 점검만 하고 부하를 보내지 않는다(`-LoadHost` 없어도 됨). 알려 준 다음 회차부터 1씩 올려 `-PerformanceId`로
  넘기면 실행마다 운영 DB에 묻지 않는다. 03-3은 실행 직전·직후 주문 ID 범위로 한 번씩 묻는다(최댓값, 중복 판매).
- 장시간은 `-DurationSeconds 180`(check3m), `900`(hold), `<200000 ÷ N>`(confirm). 2분 넘는 실행은 요청 스레드가 30초 연달아
  꽉 차면 run-step이 원격 Gatling을 `pkill`로 멈추고 FAIL(aborted)로 끝낸다.
- run-step은 500 users/sec(`-MaxUsersPerSecond`)를 넘는 값을 거부한다(2026-11-17 "40,80"이 4080으로 넘어간 일 뒤의 안전 한도).
  시작 직후 결과 폴더 이름(`…-<N>ups-<초>s`)으로 부하 값을 확인한다.
- 지표 통로가 죽으면 FAIL이 아니라 INVALID(`tunnel closed`)로 끝난다. 새 회차로 다시 잰다.
- 운영 Core·DB는 사양이 낮다. 부하 말고 점검으로 운영을 건드리는 일은 최소로 한다(사용자 결정 2026-10-19, capacity-log P-020).

## 준비

측정을 시작할 때마다 한다. 사람이 줄 값은 없다. 명령은 ticket 저장소 루트(최신 master)에서 실행하고, 항목마다 결과를 일지 "조건"에 적는다.

1. **켜기.** `terraform -chdir=ops/terraform apply -auto-approve -input=false -var on=true -var core_count=<N> -var loadgen_count=1`(15~20분).
   `loadgen_count`를 빼면 0이라 부하 발생기가 꺼지므로 대수를 바꿀 때도 넣는다. 켜는 순서·시간은
   [Terraform README](../../../ops/terraform/README.md#켜고-끄는-순서와-시간)가 원본이다. 서버를 새로 만들었거나 관측 설정을 잃었으면
   [next-start-runbook.md](../../../ops/datadog/next-start-runbook.md)의 "한 번만"을 먼저 한다.
2. **떴는지 확인.** `aws ecs wait services-stable --cluster ticket --services ticket-be`, 대상 그룹 `ticket-core-tg` 대상이 모두 healthy,
   `nslookup oneticket.site`가 ALB를 가리킴, misc 서버가 `aws ssm describe-instance-information`에 `Online`,
   부하 발생기 IP = `terraform -chdir=ops/terraform output -json loadgen_ips`의 첫 값, `ssh ubuntu@<IP> true`가 됨.
   Datadog은 next-start-runbook "매번 · 측정 전" 2~3(대시보드 값, RDS CPU 크레딧)을 본다.
3. **측정 계정.** `/ticket/prod/loadtest/DB_PASSWORD`가 없으면 Claude가 만들고, 있으면 `GRANT`만 다시 실행해 권한을 맞춘다(여러 번 실행해도 같다).
   misc 서버로 RDS 5432를 SSM 포트 포워딩하고([운영 DB에 접속하기](../../../ops/terraform/README.md#운영-db에-접속하기)),
   앱 계정(`/ticket/prod/core/SPRING_DATASOURCE_PASSWORD`)으로 붙는다. 비밀번호는 무작위로 만들어 표준 입력으로만 넘기고 같은 값을 SecureString으로 저장한다.

   ```sql
   CREATE ROLE loadtest_ro LOGIN PASSWORD '<무작위>';
   GRANT CONNECT ON DATABASE ticket_core_db TO loadtest_ro;
   GRANT USAGE ON SCHEMA public TO loadtest_ro;
   GRANT SELECT ON members, orders, order_seats, performances, booking_performance_sales_policies TO loadtest_ro;
   ```

4. **15초 멈춤 확인.** `role=measure` 서버에 `aws ssm send-command`(AWS-RunShellScript)로 무부하 `top -b -d 1 -n 60`을 돌려
   `dockerd`·`containerd`가 15초 간격으로 튀는지 본다(E-12-4, Agent의 docker 수집 2026-11-10). 튀면 멈춘다.
5. **점검.** `run-step.ps1 -Prod -Ecs -CheckOnly`. 출력과 `prod-conditions.json`·`server-conditions.txt`를 일지 "조건"에 옮긴다.
   commit이 측정할 commit과 다르면 사용자가 배포한다(`gh run list --workflow deploy.yml --limit 5`). 회차가 모자라면 "데이터"대로 보충한다.
6. **예열.** 새로 뜬 Core는 JVM이 차갑다(`coreUptimeSeconds`가 짧다). 첫 실행은 `-Label warmup -UsersPerSecond 5`로 하고 판정에 쓰지 않는다.
   대수를 바꾸면 새 태스크가 뜨므로 다시 한다.
7. **Smoke.** 처음 측정하거나 데이터·시나리오를 바꾼 뒤에는 1 users/sec × 5초를 먼저 돌린다(core-capacity.md 4단계).

**데이터**(core-capacity.md 3단계). 다음 대형 회차가 없으면 Claude가 [seed README](../../../seed/README.md#운영-규모를-가정한-적재회원-100만주문-500만)의
명령을 [운영 실행](../../../seed/README.md#운영-실행)대로(15432 터널, 앱 계정) 실행한다. 회차 수는 더할 수가 아니라 전체 개수다.
넣기 전에 RDS 남은 용량을, 넣은 뒤에는 통계 갱신(`ANALYZE orders, order_seats, members`)을 확인한다.

**앞단 상한**(core-capacity.md 2단계)은 `server-conditions.txt`(태스크 cpu·memory, `JAVA_TOOL_OPTIONS`, `DD_PROFILING_*`),
run-step이 읽는 Hikari·Tomcat 최대, `-CheckOnly`가 읽는 RDS `max_connections`로 본다.

- Core 태스크는 cpu 1792(1.75 vCPU)·memory 2560MiB(`ops/ecs/ticket-be.json`)로, 측정용 서버(`role:measure`, c6i.large 2 vCPU)에
  Datadog 데몬 Agent와 함께 하나씩 뜬다. 1.75 vCPU가 상한인지 몫인지는 아직 모른다(gatling P-049).
- Core JVM은 `-Xmx` 없이 기본 힙, Hikari 10·Tomcat 200(기본값), Datadog 트레이서와 프로파일러(CPU 표본+할당)가 켜져 있다.
- RDS `max_connections`는 79(db.t4g.micro, 2026-10-17)다. Core 대수 × Hikari 10에 다른 연결을 더해 넘지 않는지 본다.

## 대수별 측정

준비가 끝나면 Core 대수를 D3-3 순서([수평 확장 결정](../../../docs/plans/scale-out-decisions.md))로 바꾸며 SKILL.md 3~5단계를 이어서 한다.

1. `core_count=1`: 예열 → 사다리 → 첫 FAIL 재현·진단 → 좁히기로 후보 C1 → C1 × 3분 확인.
2. `core_count=2`로 준비 1·2·6을 다시 하고 사다리 → C2 → 3분 확인. 확장 곡선 C2 ≥ C1 × 1.7을 본다(D0-1).
3. `core_count=3`으로 같은 방법 → C3.

사다리 간격은 core-capacity.md "측정 순서" 5단계가 원본이다. 고정 상한은 없고 run-step의 500 users/sec 안전 한도만 있다.
2대·3대의 시작점은 문서에 정한 것이 없다. 앞 대수의 C × 대수 근처에서 시작해 사다리로 찾는다.
15분·확정은 여기서 하지 않는다. 최대치에 이르렀다고 사용자가 정하면 `/core-capacity-confirm`으로 한다(2026-11-17).
끝나면 일지(capacity-log)를 쓰고 대수별 C와 3분 확인 결과, 각 첫 FAIL의 원인, 켜 둔 시간을 보고한다. 환경은 켠 채로 둔다.

## 포화 판단

Datadog 컨테이너 지표로 한다. `core-metrics.tsv`·`summary.json`의 `processCpuMax`는 Core 안의 actuator를 긁어서,
요청 스레드가 다 찬 포화 구간에는 늦은 값·`TIMEOUT`을 남긴다(gatling P-046). 포화 전 구간에만 쓴다.

- 창: `summary.json`의 `client.injectionWindowUtc`(첫 입장~마지막 입장). 표본은 15초마다 찍히고 시각 T의 값은 T 앞 15초를 덮으므로
  T가 `시작+12초 ~ 끝+12초`인 표본을 평균한다(30초 실행이면 2~3개).
- CPU 대기: `avg:container.cpu.partial_stall{ecs_container_name:ticket-be} by {host}`(ns/초, 1e7로 나누면 %). 가장 바쁜 태스크 값으로 본다.
- CPU 사용: `avg:container.cpu.usage{ecs_container_name:ticket-be} by {host}`(나노코어, 1e9로 나누면 코어. 태스크 1.75 vCPU, 서버 2 vCPU).
- 판정: CPU 대기 70% 이상이면 **포화**, 40% 미만이면 **포화 아님**(짧은 멈춤), 그 사이는 **애매**해 재현·3분 실행으로 가른다.
  근거는 11-17~19 30초 실행의 FAIL 24개다. 포화 16개는 CPU 대기 71~95%·CPU 1.44~1.75코어, 포화 아님 4개는 28~37%, 애매 4개는 52~69%였다(gatling P-053).
- 직접 보려면: Datadog Metrics Explorer에 위 두 쿼리를 넣고 시간을 실행 창(+15초)으로 맞춘다.

## 부하 발생기

Gatling은 부하 발생기 EC2(`ticket-load-test`, c6i.xlarge 4 vCPU, 세 대 중 `loadgen_count`만큼 켠다)에서 SSH로 돌린다(사용자 결정
2026-10-17). 이 PC의 회선과 Windows 임시 포트(P-012)가 결과에 섞이지 않게 하려는 것이다. 공인 IP는 켤 때마다 바뀌어 `loadgen_ips`에서 읽고
파일에 두지 않는다. 키는 `ticket-test-key-01.pem`(`-KeyPath`를 비우면 `~/.ssh/`부터 찾는다). 토큰·피더 생성, 지표 수집, 판정은 이 PC가 하고
토큰은 파일로 보내므로 부하 발생기에 JWT secret이 가지 않는다. run-step은 `-LoadHost`를 하나만 받는데, 한 대는 200 users/sec 위에서
주입이 ±15%를 넘게 튈 수 있다(gatling P-035, 여러 대 지원은 미구현). `run-distributed-booking.ps1`은 Core 쪽 판정이 없어 쓰지 않는다.

## 실행 사이

30초 실행이라 중간에 끊지 않는다. run-step은 실행 전에 Core마다 원래대로 돌아왔는지 5초 간격으로 최대 3분 기다린다.
health UP, Hikari pending 0, 바쁜 요청 스레드 5개 이하. 돌아오지 않으면 중단(2)으로 끝나고, 다음 실행을 하지 않고 보고한다.
5xx와 executor 적체는 [operations.md](../../../docs/operations.md#core-용량-관측)의 "Core 용량 관측"으로 따로 본다.

## 진단

`run-step.ps1` 결과(`summary.json`, `core-metrics.tsv`, prometheus 전후)는 로컬과 같게 본다. 그 밖에는 다음을 쓴다.

- **Datadog APM.** 서비스 `ticket-be`(이름은 바꾸지 않는다), `env:prod`, 사이트 us5. span은 표본이라 요청별 시간 분포는 run-step의
  Core 히스토그램으로 보고, span은 느린 요청의 하위 span(DB 쿼리, Redis)이 어디서 길어졌는지 보는 데 쓴다.
  한 실행만 찾기: `service:ticket-be env:prod @load_test.run_id:<runId>`(`summary.json`의 `runId`). 로그는 그 span의 trace에서 연다.
  span 시간은 DB·연결·CPU 차례 기다림이 섞여 CPU 순위로 쓰지 않는다(2026-11-18 운영에서 같은 구간 Core CPU의 약 다섯 배).
- **Datadog 프로파일러.** Core 태스크 정의가 CPU 표본과 메모리 할당만 켠다([operations.md](../../../docs/operations.md#core-용량-관측)).
  CPU 플레임 그래프로 어느 코드가 CPU를 쓰는지, 엔드포인트 보기로 API별, 할당 플레임 그래프로 사용자당 할당을 본다.
  요청 안의 단계별 CPU(숫자로 남길 값)는 [profile-breakdown.md](profile-breakdown.md)의 절차로 읽는다. 켠 실행과 끈 실행의 숫자는
  섞지 않는다(`server-conditions.txt`의 `DD_PROFILING_*`). 측정은 켠 채로 한다. 켜면 사용자당 CPU가 약 10% 늘지만(gatling P-041)
  "측정은 끈 채로" 규칙은 지웠다(사용자 결정 2026-11-19).
- **서버.** Core 서버는 `role:measure`다. Datadog은 10~15초 단위라 1초 단위 멈춤은 그 서버에서 SSM으로 `top -b -d 1`을 돌려 본다
  (준비 4와 같은 `aws ssm send-command`, next-start-runbook "매번").
- **스레드 덤프.** 운영에서는 받지 않는다. `jcmd`가 없고 ECS Exec이 꺼져 있으며, run-step `-ThreadDumps`는 로컬 Core에서만 된다.
  요청 스레드가 무엇을 기다리는지는 Datadog 프로파일러와 컨테이너 지표(CPU 대기), Hikari·Tomcat 지표로 본다.
- **RDS.** 느린 SQL·`auto_explain` 계획·락 대기 로그와 Performance Insights는 next-start-runbook "매번"이 원본이다.
  Performance Insights는 **7일이 지나면 사라지므로** 측정 뒤 7일 안에 캡처해 일지에 붙인다. db.t4g.micro는 크레딧 방식이라
  사다리 중 CPU가 한계처럼 보이면 크레딧 잔고부터 본다.
- **DB 대기.** [operations.md](../../../docs/operations.md)의 `pg_stat_activity` 쿼리를 관측 전용 계정으로 사용자가 실행한다.

## 정리

- 데이터는 측정 중에도 끝난 뒤에도 지우지 않는다. 실행마다 새 회차를 쓰고, 고친 뒤 같은 데이터 조건으로 다시 재기 위해서다.
  남는 것은 부하 회차의 주문, 배경 주문(`created_by = 'LOAD_TEST_BACKGROUND'`), 부하 회원이다. 지울지와 SQL은 사용자와 정하고 실행은 사용자가 한다.
- Redis의 선택(5분)과 선점(600초)은 저절로 풀리고 PENDING 주문은 만료 worker가 처리한다. 끄면 ElastiCache가 지워진다.
- **끄기**(사용자가 끄라고 할 때만): `terraform -chdir=ops/terraform apply -auto-approve -input=false -var on=false`.
  DNS가 원래 A 레코드로 돌아가고 부하 발생기도 꺼지며 RDS는 정지한다. 끈 뒤 남은 서버와 RDS 7일 자동 시작은
  [Terraform README](../../../ops/terraform/README.md)와 next-start-runbook "끝나면"이 원본이다.

## 다른 PC에서 준비

한 번만 한다. `ticket`과 `gatling-test`를 같은 상위 폴더에 clone하고, `ticket-test-key-01.pem`을 `~/.ssh/`에 두고,
JDK 21 이상(토큰·피더 생성)·AWS CLI(자격 증명 포함)·psql·Terraform을 설치한다. 그다음 ticket 저장소에서 `/core-capacity prod-ecs`를 실행한다.
