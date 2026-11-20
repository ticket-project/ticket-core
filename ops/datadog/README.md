# Datadog 정의

Datadog(us5, GitHub 학생 팩 Pro)에 올린 대시보드·알림의 원본이다. 화면에서 바꾸면 여기 JSON도 같이 바꾼다.

| 폴더·파일 | 내용 |
| --- | --- |
| `dashboards/` | 대시보드 4개 |
| `monitors/` | 알림 30개와 바꾼 기록(`monitors/README.md`) |
| `apply.py` | 위 두 폴더를 Datadog에 반영하는 스크립트(아래 "반영") |
| `next-start-runbook.md` | 다음 부하 테스트 때 서버를 켠 직후 한 번 하는 관측 설정과, 측정마다 하는 확인 |

정리 전 대시보드 4개·알림 26개(2026-11-12 백업, SDK 응답 그대로라 필드가 camelCase)는 git 커밋 `b794a7ea`의 `ops/datadog/backup-2026-11-12/`에 있다.
되살릴 때는 Datadog API 형식(snake_case)으로 바꿔야 한다.

## 반영

알림은 이름, 대시보드는 제목으로 Datadog에서 찾아 고치고, 없으면 만든다. 알림은 반영 전에 Datadog 검사(validate)를 거친다.
API 키와 애플리케이션 키는 Datadog `Organization Settings`에서 만들고, 값은 저장소에 두지 않는다.

```bash
export DATADOG_API_KEY=<API 키> DATADOG_APP_KEY=<애플리케이션 키> DATADOG_SITE=us5.datadoghq.com
python ops/datadog/apply.py --dry-run
python ops/datadog/apply.py
```

- `--dry-run`: 검사만 하고 무엇을 고치고 만들지 출력한다.
- `--prune`: 저장소에 없는 `managed-by:ops-datadog` 알림을 지운다. 주지 않으면 목록만 출력한다.
- 알림 이름이나 대시보드 제목을 바꾸면 새로 만들어진다. 기록을 이어 가려면 반영 전에 Datadog 화면에서 이름을 먼저 바꾼다.
- 키가 없으면 화면으로 넣는다: 알림은 `Monitors > New Monitor > Import from JSON`, 대시보드는 대시보드의 `Configure > Import dashboard JSON`.

## 2026-11-17 ECS 전환에서 바꾼 것

운영이 ECS on EC2로 옮겨 서버를 켤 때마다 새로 만들어지므로(인스턴스 ID가 매번 바뀜) 고정 호스트 이름을 쓰지 않고 이름표로 거른다
([E-12-6](../../docs/plans/scale-out-decisions.md#e-12-datadog로그)). 2026-11-17 측정 중 실제로 들어온 이름표는 아래와 같다.

| 대상 | 이름표 |
| --- | --- |
| ECS 서버 | `ecs_cluster:ticket`, 측정용(Core·queue-api, c6i.large) `role:measure`, 기타용(FE·scheduler, t3.small) `role:misc` |
| 앱 | `service:ticket-be`·`ticket-queue-api`·`ticket-queue-scheduler`, `env:prod` |
| 컨테이너 | `ecs_container_name:ticket-be` 등. `container_name`은 `ecs-ticket-be-3-ticket-be-…`처럼 태스크마다 바뀐다 |
| ECS 서비스 지표 | `aws.ecs.service.desired`·`running`의 `clustername:ticket`, `servicename:…` |
| AWS 연동 | RDS `dbinstanceidentifier:ticket-core-db`, ALB `name:ticket-alb`(대상 그룹 `targetgroup:…`), ElastiCache `cacheclusterid:ticket-core-redis-001`·`ticket-queue-redis-001` |
| 부하 발생기 | EC2 Name `name:ticket-load-test`(호스트 `loadgen-1`) |

- Redis는 자체 컨테이너(`redis.*`)에서 ElastiCache로 바뀌어, Redis 알림·대시보드는 AWS 연동 지표(`aws.elasticache.*`, 1분 단위, 몇 분 늦음)로 본다.
  RDS·Redis 점검 전용 에이전트(E-12-5)가 2026-11-17 측정 때는 없어 `redis.*`·`postgresql.*` 지표가 들어오지 않았다. 이 에이전트는
  `ops/terraform/datadog-checks.tf`로 더했고 다음 `on=true`부터 뜬다(`redis.*`는 `redis:core`·`redis:queue` 이름표). `postgresql.*`는
  SSM에 `datadog` DB 비밀번호를 넣어야 들어온다([Terraform README](../terraform/README.md)).
- nginx가 없어져 부하 테스트 대시보드의 nginx 칸을 ALB 칸으로 바꿨다.
- AWS 연동은 9개다. 2026-11-17에 `[infra] NAT Gateway` 알림이 쓰는 NAT Gateway를 켰다. E-12-8에서 정한 ECS·Auto Scaling·
  Certificate Manager·S3는 쓰는 알림·대시보드가 없어 켜지 않았다. ECS 서비스 지표(`aws.ecs.service.*`)는 ECS를 켜지 않아도 들어온다.
- 데몬 Agent 태스크 정의(`datadog-agent`)는 콘솔로 등록했던 것을 `ops/terraform/ecs.tf`로 옮겼다. 체크마다 상태를 보내도록
  `DD_INTEGRATION_CHECK_STATUS_ENABLED=true`를 더했다(Agent 기본값은 꺼짐).

## 2026-11-12 정리에서 정한 것

- 서비스 이름: Core `ticket-be`, queue `ticket-queue-api`·`ticket-queue-scheduler`. env는 `prod`, `local`.
- 호스트 이름(`DD_HOSTNAME`): `ticket-core-prod`, `ticket-queue-prod`, `loadgen-1`, `ticket-local`. ECS 전환(2026-11-17)으로 `loadgen-1`·`ticket-local`만 남았다.
- 알림은 받는 곳(@핸들) 없이 상태만 본다. 서버를 평소 꺼 두므로 `notify_no_data`는 끈다.
- 무료 범위만 쓴다: 인프라·APM 호스트 10, 로그 수집 월 500GB, 컨테이너 50, Lambda 10, API 테스트 1만. DBM·Live Processes는 쓰지 않는다.
  프로파일러는 2026-11-18부터 Core에 CPU 표본·할당만 켰고(`ops/ecs/ticket-be.json`의 `DD_PROFILING_*`), 측정도 켠 채로 한다.
  DB 부하는 RDS Performance Insights(7일 무료 보관)와 PostgreSQL 로그(`auto_explain`)로 본다.
- AWS 연동 지표 수집은 EC2, EBS, RDS, Lambda, CloudWatch Logs, ALB, ElastiCache, Billing 8개만 켰다. 새 서비스 자동 켜기는 껐다.
  (2026-11-17 NAT Gateway를 더해 9개)
- 로그 색인 `main`에 nginx 2xx·3xx 제외 규칙을 넣었다(수집은 하되 색인하지 않음). ECS 전환으로 nginx가 없어져 지금은 걸리는 로그가 없다.
- RDS 파라미터 그룹 `ticket-core-pg18`을 만들어 같은 날 연결·재부팅했다(순서서 1단계). 서버 쪽 적용 상태는 순서서 맨 위에 적는다.
- Core 호스트는 docker 체크를 꺼 두므로(15초 멈춤 원인) `docker.*`·`container.restarts` 지표가 없다. ECS 서버도 같다(E-12-4). 컨테이너 수는 ECS 서비스 지표로 본다.
- RDS 1초 지표(Enhanced Monitoring)는 지표가 아니라 로그(`@aws.awslogs.logGroup:RDSOSMetrics`)로 들어오고, 대시보드는 로그 측정값으로 그린다(순서서 1단계 확인).

## 비용·성능에 영향을 주는 설정

켜 둔 시간만큼 쌓이는 것들이다. 서버를 끄면 멈춘다.

| 설정 | 켜져 있는 동안 | 줄이는 법 |
| --- | --- | --- |
| RDS Enhanced Monitoring 1초 | CloudWatch Logs `RDSOSMetrics`에 시간당 약 17MB, Datadog 로그 색인 시간당 약 3,600건, forwarder Lambda 시간당 약 3,600회 | 측정이 없을 때는 RDS를 끈다. 오래 켜 둘 일이면 단위를 60초로 바꾼다 |
| RDS PostgreSQL 로그 내보내기(`log_min_duration_statement` 100ms) | 평소엔 거의 없다. 과부하에서는 느린 SQL마다 한 줄이라 RDS 디스크·CPU와 CloudWatch Logs·Datadog 색인이 함께 는다 | 로그가 숫자를 흔든다고 의심되면 `1000`으로 올린다(재부팅 없음) |
| CloudWatch Logs 보관 | `/aws/rds/instance/ticket-core-db/postgresql`의 기본 보관 기간은 "만료 없음"이다 | 콘솔에서 보관 기간을 7일로 둔다 |
| Datadog Agent(Core) | 무부하 기준 약 0.03코어(2026-11-12 EC2, postgres·nginx·openmetrics 수집). ECS 서버 값은 재지 않았다 | docker·프로세스 수집은 이미 껐다 |
