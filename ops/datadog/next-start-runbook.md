# 다음 부하 테스트 시작 순서서 (Datadog·RDS 관측)

서버(EC2·RDS)는 평소 꺼 두고 측정할 때만 켠다. 이 문서는 두 부분이다.

> **2026-11-17 ECS 전환 뒤**: Core·queue·FE는 ECS on EC2로 옮겨 `ops/terraform`의 `on` 변수로 켜고 끈다([Terraform](../terraform/README.md)).
> EC2 시절의 Core·queue EC2 compose·Agent 설정(옛 3단계)과 무부하 확인(옛 6단계)은 지웠다. 필요하면 커밋 `0fb58dee`의 이 파일에서 본다.
> 1단계(RDS), 2단계(RDS 읽기 계정), 5단계(부하 발생기)는 그대로 유효하다. 4단계는 queue compose 제안만 남겼다. 알림·대시보드의 ECS 이름표는 [README](README.md)의 "2026-11-17 ECS 전환에서 바꾼 것"을 따른다.

- **한 번만**: 다음 테스트 때 서버를 켠 직후, 측정 전에 한 번 한다. 관측 설정(RDS 로그·Enhanced Monitoring, RDS 읽기 계정,
  부하 발생기 Agent)을 바꾼다. 끝나면 이 절은 다시 하지 않는다.
- **매번**: 측정할 때마다 한다.

**적용 상태(2026-11-12)**: 1·2·5단계는 적용했다(1단계 5번 forwarder 트리거 포함). 4단계 제안은 적용하지 않았다.

서버를 새로 만들거나 설정을 잃었을 때는 이 절을 처음부터 다시 따른다.

측정 절차 자체(준비·예열·사다리·판정)는 [core-capacity 스킬의 production.md](../../.agents/skills/core-capacity/production.md)가 원본이다.
측정 중 환경 켜기(`terraform apply`)·측정 계정·대형 회차 보충은 Claude가 한다([production.md](../../.agents/skills/core-capacity/production.md) 머리말). 그 밖의 운영 서버 쓰기(AWS 콘솔, DB 계정 변경)는 사용자가 하고, Claude는 명령을 준비하고 결과를 함께 읽는다.
비밀값은 이 문서·명령 기록·채팅에 남기지 않는다. `<…>`는 그 자리에서 채운다.

정한 이름(2026-11-12):

| 대상 | 이름 |
| --- | --- |
| Core 호스트 | `ticket-core-prod`(옛 EC2, 2026-11-19 종료). ECS 전환 뒤에는 호스트 이름 없이 `role:measure` 서버 |
| queue 호스트 | `ticket-queue-prod`. ECS 전환 뒤에는 queue-api `role:measure`, scheduler `role:misc` 서버 |
| 부하 발생기 | `loadgen-1` (EC2 Name `ticket-load-test`) |
| 로컬 PC | `ticket-local` |
| RDS | `ticket-core-db` (PostgreSQL 18.3, db.t4g.micro, ap-northeast-2) |
| APM 서비스 | `ticket-be`(Core), `ticket-queue-api`, `ticket-queue-scheduler` |
| 대시보드 | `[loadtest] 부하 테스트 한 화면` |

## 한 번만 (다음 테스트 때)

순서대로 한다. 1(재부팅)이 끝나야 2에서 DB에 붙을 수 있다.

### 1. RDS 파라미터 그룹·Enhanced Monitoring·로그 내보내기

**누가**: 사용자(AWS 콘솔, 서울 리전). **걸리는 시간**: 10~15분(재부팅 포함).

1. RDS `ticket-core-db`를 **시작**한다. 상태가 `사용 가능`이 될 때까지 기다린다.
2. 파라미터 그룹 `ticket-core-pg18`(family postgres18)은 2026-11-12에 아래 값으로 만들어 두었다(Claude, 저장 후 값 확인함).
   `track_io_timing`·`track_activity_query_size`·`log_checkpoints`는 postgres18 기본값이 이미 아래 값이라 바꾸지 않았다.

   | 파라미터 | 값 | 이유 |
   | --- | --- | --- |
   | `log_min_duration_statement` | `100` | 100ms 넘는 SQL을 로그로 |
   | `log_lock_waits` | `1` | `deadlock_timeout`(1초) 넘게 락을 기다리면 로그 |
   | `log_temp_files` | `0` | 정렬·해시가 디스크로 넘치면 전부 로그 |
   | `log_autovacuum_min_duration` | `1000` | 1초 넘는 autovacuum 로그 |
   | `log_checkpoints` | `1` | checkpoint 시점·쓰기량 |
   | `track_io_timing` | `1` | 쿼리별 I/O 시간(Performance Insights·`pg_stat_statements`) |
   | `track_activity_query_size` | `4096` | 긴 SQL이 잘리지 않게 |
   | `shared_preload_libraries` | `pg_stat_statements,pg_tle,auto_explain` | 기본값 `pg_stat_statements,pg_tle`를 **지우지 않고** 더했다 |
   | `auto_explain.log_min_duration` | `200` | 200ms 넘는 SQL의 실행 계획 로그 |
   | `auto_explain.log_analyze` | `0`(기본) | 켜면 모든 쿼리에 실측 비용이 붙어 t4g.micro에서 측정을 흔든다 |

3. `수정`에서 한 번에 바꾼다.
   - DB 파라미터 그룹: `default.postgres18` → `ticket-core-pg18`
   - 모니터링: Enhanced Monitoring 켜기, 단위 **1초**, 역할은 `기본값`(콘솔이 `rds-monitoring-role`을 만든다)
   - 로그 내보내기: **PostgreSQL 로그** 체크
   - 수정 예약: **즉시 적용**
4. 상태가 `사용 가능`으로 돌아오면 **재부팅**한다. `shared_preload_libraries`는 재부팅해야 들어간다.
5. Enhanced Monitoring 지표를 Datadog으로 보낸다. RDS는 이 지표를 CloudWatch Logs의 `RDSOSMetrics` 로그 그룹에 쓴다.
   PostgreSQL 로그 그룹은 Datadog forwarder가 자동으로 구독하지만, 2026-11-12 확인 결과 `RDSOSMetrics`는 구독하지 않았다.
   AWS 콘솔 Lambda → `datadogintegration-forwarderstack-…-forwarder-…` → **트리거 추가** → CloudWatch Logs →
   로그 그룹 `RDSOSMetrics`, 필터 이름은 아무거나, 필터 패턴은 비운다.

**확인**

- 콘솔 `구성` 탭의 파라미터 그룹 옆이 `동기화됨`(재부팅 전엔 `재부팅 보류 중`).
- 2단계의 psql에서:

  ```sql
  SHOW shared_preload_libraries;          -- pg_stat_statements,pg_tle,auto_explain
  SHOW log_min_duration_statement;        -- 100ms
  SHOW auto_explain.log_min_duration;     -- 200ms
  SHOW track_io_timing;                   -- on
  ```

- CloudWatch Logs에 `/aws/rds/instance/ticket-core-db/postgresql` 로그 그룹이 생겼다.
- Datadog Logs `@aws.awslogs.logGroup:RDSOSMetrics`에 1초마다 한 건씩 들어온다(5번을 한 뒤 몇 분 안). 안 보이면 forwarder의
  트리거 목록에 `RDSOSMetrics`가 있는지 본다.
- 이 로그는 forwarder가 지표(`aws.rds.cpuutilization.total` 등)로 바꾸지 않는다. 바꾸려면 Datadog의 RDS Enhanced 전용 Lambda를
  따로 설치해야 해서, 대신 로그 측정값(measure) 8개를 만들어 대시보드가 로그에서 바로 그린다(2026-11-12):
  `@cpuUtilization.total|user|system|wait|steal`, `@loadAverageMinute.one`, `@tasks.running`, `@tasks.blocked`.
  Datadog 조직 설정이라 저장소에는 없다. 지워졌으면 Logs → 왼쪽 facet 목록 **+ Add** → Measure 탭에서 같은 경로로 다시 만든다.
  `steal`은 T 계열 CPU 크레딧이 바닥나 AWS가 CPU를 묶을 때 오른다.
- Datadog Logs `host:ticket-core-db source:postgresql`에 로그가 들어온다(로그 그룹 `/aws/rds/instance/ticket-core-db/postgresql`).

**주의**: 과부하 구간에서는 100ms 넘는 SQL이 쏟아져 로그 쓰기 자체가 DB를 바쁘게 할 수 있다. 로그 때문에 숫자가 흔들린다고
의심되면 `log_min_duration_statement`를 `1000`으로 올린다. 동적 파라미터라 재부팅이 필요 없다.

**되돌리기**: `수정`에서 파라미터 그룹을 `default.postgres18`로, Enhanced Monitoring 끄기, 로그 내보내기 해제 → 즉시 적용 → 재부팅.

### 2. RDS에 Datadog 읽기 계정

**누가**: 사용자. **걸리는 시간**: 5분.

[운영 DB에 접속하기](../terraform/README.md#운영-db에-접속하기)대로 이 PC의 15432에 터널을 연 뒤 master 계정으로 붙는다.
비밀번호는 psql이 묻는다. 이 계정은 ECS의 RDS 점검 에이전트(`ops/terraform/datadog-checks.tf`)가 쓴다.

```bash
psql "host=127.0.0.1 port=15432 dbname=ticket_core_db user=postgres sslmode=require"
```

```sql
CREATE USER datadog;
\password datadog
GRANT pg_monitor TO datadog;
```

- `\password`는 화면에 비밀번호를 보이지 않고 묻는다. SQL에 비밀번호를 적지 않아 기록에 남지 않는다. 이 비밀번호는 SSM `/ticket/prod/datadog/POSTGRES_PASSWORD`에만 넣는다(`datadog-checks.tf`).
- 세 줄을 **한 줄씩** 입력한다. 한꺼번에 붙여 넣으면 `\password`가 다음 줄(`GRANT …`)을 비밀번호 답으로 먹어서,
  비밀번호도 권한도 안 들어간다(2026-11-12 실제로 겪음. `GRANT ROLE` 응답이 없으면 권한이 안 들어간 것이다).
- IntelliJ 같은 DB 도구로 같은 터널(`127.0.0.1:15432`)에 붙어도 된다. `\password`는 psql 전용이라, 그때는
  `CREATE USER datadog WITH PASSWORD '<비밀번호>';`로 만든다. 도구의 쿼리 이력에 비밀번호가 남으니 실행 뒤 지운다.
  도구가 수동 커밋(`Tx: Manual`)이면 커밋해야 다른 접속에서 보인다.
- DBM을 쓰지 않으므로 `datadog` 스키마와 explain 함수는 만들지 않는다.
- `pg_stat_statements` 확장은 Datadog 기본 수집에 필요 없다. 사람이 psql로 상위 SQL을 볼 때만 쓴다. 쓰려면
  `CREATE EXTENSION IF NOT EXISTS pg_stat_statements;`(1단계 재부팅 뒤에만 된다).

**확인**

```bash
psql "host=127.0.0.1 port=15432 dbname=ticket_core_db user=datadog sslmode=require" \
  -c "select numbackends, xact_commit from pg_stat_database where datname = 'ticket_core_db';"
```

한 줄이 나오면 된다.

**되돌리기**: master로 `DROP USER datadog;`

### 4. queue Agent 설정 제안(EC2 시절, 미적용)

queue EC2에서 한 번 하던 호스트 이름 설정과 루트 볼륨 복원 절차는 커밋 `0fb58dee`의 이 파일에 있다.
아래는 [남은 작업](../../docs/todo.md)이 가리키는 제안이라 남긴다.
ECS 전환 뒤 queue-api·scheduler는 ECS 데몬 Agent(`ops/terraform/ecs.tf`, docker 수집·Live Processes 끔)로 보낸다.

**제안(저장소 수정, 미적용)**: 오래 가게 하려면 `ticket-queue/deploy/docker-compose.yml`의 `datadog-agent`에 아래를 넣어 배포한다.
Core에서 15초 멈춤을 만든 docker 수집과 Pro에 없는 Live Processes가 queue에도 켜져 있다.

```yaml
    environment:
      DD_HOSTNAME: ${DD_HOSTNAME:-ticket-queue-prod}
      DD_PROCESS_AGENT_ENABLED: "false"          # 지금 "true"
    volumes:
      - ./datadog/docker.d:/etc/datadog-agent/conf.d/docker.d:ro   # 빈 폴더: docker 체크 끔
```

### 5. 부하 발생기 EC2: 가벼운 Agent

**누가**: 사용자(부하 발생기 `ticket-load-test` 중 측정에 쓰는 한 대, SSH). **걸리는 시간**: 10분.

호스트 지표(CPU·메모리·네트워크)만 보낸다. APM·로그·프로세스·docker 수집은 끈다. 부하 발생기가 막혔는지(INVALID)를 Core 지표와 같은 화면에서 보기 위해서다.

Docker가 있으면:

```bash
mkdir -p /home/ubuntu/datadog/docker.d      # 빈 폴더: docker 체크 끔
sudo docker run -d --name datadog-agent --restart unless-stopped \
  --pid host --cgroupns host --network host \
  -e DD_API_KEY=<키> -e DD_SITE=us5.datadoghq.com -e DD_HOSTNAME=loadgen-1 -e DD_ENV=prod \
  -e DD_APM_ENABLED=false -e DD_LOGS_ENABLED=false -e DD_PROCESS_AGENT_ENABLED=false \
  -v /var/run/docker.sock:/var/run/docker.sock:ro \
  -v /proc/:/host/proc/:ro \
  -v /sys/fs/cgroup/:/host/sys/fs/cgroup:ro \
  -v /home/ubuntu/datadog/docker.d:/etc/datadog-agent/conf.d/docker.d:ro \
  gcr.io/datadoghq/agent:7.81.1
```

`--network host`는 컨테이너가 아니라 호스트의 네트워크 지표(`system.net.bytes_sent`)를 재기 위해서다. 명령행의 API 키는 shell 기록에 남으므로
끝나면 `history -d`로 지우거나, 키를 `--env-file`(chmod 600)로 넘긴다.

Docker가 없으면(2026-11-12 `loadgen-1`이 이 경우였다) 설치 스크립트로 패키지를 깔고, 설정 파일은 직접 쓴다.

```bash
 DD_API_KEY=<키> DD_SITE=us5.datadoghq.com DD_HOSTNAME=loadgen-1 DD_ENV=prod DD_AGENT_MAJOR_VERSION=7 DD_AGENT_MINOR_VERSION=81.1 \
  bash -c "$(curl -L https://install.datadoghq.com/scripts/install_script_agent7.sh)"
```

- 맨 앞 공백은 셸 기록에 키를 남기지 않으려는 것이다(Ubuntu 기본 `HISTCONTROL=ignoreboth`).
- 2026-11-12에는 스크립트가 `Setting up datadog-signing-keys` 다음에서 멈췄다. 오류 기록용 `sudo tee`가 다른 터미널(pts)에 붙어
  멈추는 것으로 보인다(추정). 3분 넘게 그대로면 다른 SSH 창에서 `dpkg -l datadog-agent datadog-signing-keys | tail -2`가 둘 다
  `ii`인지 보고, 그렇다면 설치 창에서 `Ctrl+C`로 끝낸다. 패키지는 깔렸고 설정 파일 쓰기와 시작만 남은 상태다.

설정 파일을 통째로 쓰고 켠다(스크립트가 끝까지 돈 경우에도 이 내용으로 덮어쓴다).

```bash
 sudo tee /etc/datadog-agent/datadog.yaml >/dev/null <<'EOF'
api_key: <키>
site: us5.datadoghq.com
hostname: loadgen-1
env: prod
apm_config:
  enabled: false
logs_enabled: false
process_config:
  process_collection:
    enabled: false
EOF
sudo chown dd-agent:dd-agent /etc/datadog-agent/datadog.yaml && sudo chmod 640 /etc/datadog-agent/datadog.yaml
sudo systemctl enable --now datadog-agent && sleep 20 && sudo datadog-agent hostname
```

부하 발생기는 측정에 쓰는 대수만큼만 설치한다. 늘리면 `loadgen-2`처럼 이름만 바꾼다. `[loadtest]` 대시보드와
`loadtest-loadgen-cpu-high` 알림은 EC2 Name `ticket-load-test`로 거르므로 그대로 둔다.

**확인**: `sudo docker exec datadog-agent agent status`(설치 스크립트면 `sudo datadog-agent status`)의 Hostname이 `loadgen-1`,
`docker` 체크 없음. Datadog Infrastructure에 `loadgen-1`.

**되돌리기**: `sudo docker rm -f datadog-agent` / 설치 스크립트면 `sudo apt-get remove -y datadog-agent`.

## 매번 (측정할 때마다)

**측정 전**

1. `ops/terraform`에서 `terraform apply -var="on=true" -var="loadgen_count=1"`로 켠다(ECS 서버·ALB·NAT·ElastiCache, RDS 시작, 부하 발생기 1대).
   `loadgen_count`는 `on`과 따로 정하고 기본값이 0이라 빼면 발생기가 꺼진다. queue·함께 측정은 `-var="loadgen_count=3"`이다.
2. Datadog 대시보드 `[loadtest] 부하 테스트 한 화면`을 연다. 측정 서버(`role:measure`)·Core(`service:ticket-be`)·부하 발생기와 RDS `ticket-core-db` 칸에 값이 들어오는지 본다.
   `[infra] 서버·비용`에서 ECS 서비스의 원하는 수와 실행 수가 같은지 본다.
3. RDS CPU 크레딧 `aws.rds.cpucredit_balance{dbinstanceidentifier:ticket-core-db}`를 본다. CloudWatch 지표라 10분쯤 늦게 들어온다.
   db.t4g.micro는 기준 CPU를 넘는 동안 크레딧을 쓴다. RDS의 T 계열은 기본 Unlimited라 잔고가 0이어도 느려지지 않고
   `aws.rds.cpusurplus_credits_charged`만큼 추가 요금이 붙는다. 잔고가 바닥이면 일지 "조건"에 적는다.
4. 이후는 [production.md](../../.agents/skills/core-capacity/production.md)의 "준비"(점검·예열)로 간다.

**측정 중·뒤**

- 1초 단위가 필요한 멈춤은 `top -b -d 1`(Core가 뜬 ECS 서버, SSM Session Manager)로 본다. Datadog은 10~15초 단위다.
- APM에서 한 실행만 찾기: `service:ticket-be env:prod @load_test.run_id:<runId>`. runId는 결과 폴더 `summary.json`의 `runId`다.
- RDS 로그(느린 SQL, `auto_explain` 계획, 락 대기): Datadog Logs `source:postgresql`, 또는 CloudWatch Logs
  `/aws/rds/instance/ticket-core-db/postgresql`.

**측정 뒤 7일 안**

- RDS Performance Insights(Database Insights 표준, 7일 보관)에서 측정 시간대의 대기 종류(wait event)와 상위 SQL을 캡처해 일지에 붙인다.
  7일이 지나면 사라진다.

**끝나면**

- `terraform apply -var="on=false"`로 끈다(RDS 중지 포함, `loadgen_count` 기본값 0이라 부하 발생기도 꺼진다).
- 끈 뒤 30분에 ECS 서버가 남았는지 본다. 남았으면 [Terraform README](../terraform/README.md)의 수동 종료 절차로 끈다.
  `[infra] ECS 서버 6시간 넘게 켜짐` 알림은 6시간 구간이라 그 전에는 울리지 않는다.
- RDS는 꺼진 지 7일 뒤 AWS가 자동으로 켠다. Datadog의 `[infra]` 알림(RDS 켜짐, ECS 서버 6시간 넘게 켜짐) 상태를 보고, 켜져 있으면 다시 끈다.
