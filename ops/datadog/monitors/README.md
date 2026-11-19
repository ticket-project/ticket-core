# Datadog 알림(모니터) 정의

이 폴더의 JSON 하나가 알림 하나다. 반영은 `../apply.py`로 한다(`../README.md`의 "반영").
옛 알림 원본(2026-11-12 정리 전)은 git 커밋 `b794a7ea`의 `ops/datadog/backup-2026-11-12/monitors/<id>.json`에 있다.

공통 설정:

- 서버(ECS·RDS)는 평소 꺼 두므로 모든 알림이 `notify_no_data: false`다. 꺼져 있는 동안 울리지 않는다.
  5xx처럼 일이 없으면 시계열 자체가 없는 지표는 `default_zero`로 감싸 "데이터 없음" 대신 정상으로 보이게 한다.
- 지표 알림은 모두 `timeout_h: 1`이다. 데이터가 끊기면 알림이 마지막 상태에 멈추므로, 끈 뒤 1시간이 지나면 Alert·Warn을 저절로 푼다.
  2026-11-17 ECS를 11:04에 끈 뒤에도 `[infra] ECS 서버 6시간 넘게 켜짐`·`[ecs] 측정 서버 load 높음`이 계속 울리고 있어서 넣었다.
- 받는 곳(@핸들)은 아직 없다. 메시지에는 뜻과 먼저 볼 곳만 적었다.
- 태그는 `service:…`, `env:prod`, `managed-by:ops-datadog`. ALB·Redis·켜짐 알림은 `service:ticket-alb`·`ticket-redis`·`ticket-infra`다.
- 서버 범위는 호스트 이름이 아니라 이름표(`ecs_cluster:ticket`, `role:measure`)이고 `by {host}`로 서버마다 따로 판정한다.
- AWS(CloudWatch) 지표는 10~15분 늦게 들어오므로 `evaluation_delay: 900`을 둔다.

## 2026-11-17 ECS 전환

ECS 서버는 켤 때마다 인스턴스 ID가 바뀌어 `host:ticket-core-prod`·`host:ticket-queue-prod` 범위의 알림 11개가 ECS를 보지 못했다.
결정은 [E-12-6](../../../docs/plans/scale-out-decisions.md#e-12-datadog로그)이다. id는 그대로 두고 내용만 덮어써 기록을 이었다.

| id | 파일 | 바꾼 것 |
| --- | --- | --- |
| 23693516 | `ecs-host-cpu.json` | `host:ticket-core-prod` → `role:measure` 서버마다 |
| 23693519 | `ecs-host-load.json` | 같음 |
| 23693523 | `ecs-host-memory.json` | → `ecs_cluster:ticket` 서버마다(기타용 t3.small 포함) |
| 23693517 | `ecs-host-disk.json` | → `ecs_cluster:ticket` 서버·장치마다 |
| 23693503 | `ecs-agent-check-degraded.json` | → `ecs_cluster:ticket` 서버·체크마다 |
| 23693504 | `ecs-container-oom.json` | → `ecs_cluster:ticket`의 `ecs_container_name`·서버마다 |
| 23693506 | `ecs-service-tasks-missing.json` | 컨테이너 6개 세기 → ECS 서비스별 원하는 수 − 실행 수 > 0이 10분 |
| 23697957 | (지움) | 컨테이너 재시작 반복. 배포·확장마다 새 컨테이너라 늘 울린다. 계속 죽으면 위 알림이 잡는다 |
| 23693537 | `infra-ecs-running.json` | Core EC2 켜짐 → ECS 서버가 6시간 내내 1대 이상(같은 `on` 스위치의 ALB·NAT·ElastiCache 포함). 꺼진 구간을 건너뛰지 않게 `default_zero`로 감쌌다(2026-11-17, 끄고 다시 켠 지 15분 만에 Alert였다) |
| 23693532 | `db-rds-cpu-surplus-credit.json` | 크레딧 잔고 < 20 → 초과 크레딧 > 250(경고 150). RDS T 계열은 Unlimited라 잔고 0이 정상이다(2026-11-17 CPU 7~30%에 잔고 0, 초과 크레딧 약 3) |
| 23693551 | `redis-memory-high.json` | 자체 Redis `redis.mem.used` → ElastiCache maxmemory 대비 % > 80, Core·queue 둘 다 |
| 23693554 | `redis-rejected-connections.json` | `redis.net.rejected` → ElastiCache `rejected_connections`, 둘 다 |
| 23693524, 23693548 | `core-http-5xx-burst.json`, `queue-api-5xx.json` | `default_zero`(5xx가 없으면 "데이터 없음"이었다). queue는 `service:ticket-queue-api`로 좁힘 |
| 23693545 | `loadtest-loadgen-cpu-high.json` | `host:loadgen-1` → `name:ticket-load-test` 서버마다(발생기를 늘려도 잡힘) |

새로 만든 알림(2026-11-17):

| 파일 | 이름 | 목적 |
| --- | --- | --- |
| `alb-5xx.json` | [alb] ALB 자체 5xx 급증 | ALB가 만든 502·503·504가 10분 20건 초과. 앱 5xx는 `core-http-5xx-burst`가 본다 |
| `alb-unhealthy-targets.json` | [alb] 비정상 대상 지속 | 대상 그룹에 unhealthy가 15분 내내(기동·배포 중 잠깐은 무시) |
| `alb-latency-high.json` | [alb] 대상 응답 시간 p95 높음 | 대상 그룹별 p95 10분 평균 2초 초과(경고 1초) |
| `db-rds-cpu-high.json` | [db] RDS CPU 높음 | 10분 평균 80% 초과(경고 60%). DB가 Core보다 먼저 막히는지 |
| `redis-cpu-high.json` | [redis] ElastiCache 엔진 CPU 높음 | Redis 명령 스레드 CPU 80% 초과(경고 60%) |
| `redis-connections-high.json` | [redis] ElastiCache 연결 수 많음 | 2,000 초과(경고 1,000). 평소 약 30이라 연결 누수를 잡는다 |
| `infra-nat-errors.json` | [infra] NAT Gateway 포트 부족·패킷 버림 | 태스크가 밖으로 못 나가는 경우. AWS 연동에 NAT를 켜야 지표가 들어온다(아래) |

## 2026-11-12 정리

2026-11-12에 옛 알림 26개를 지우거나 고치고 새 알림을 만들었다. 옛 id·이름별 처리와 그날 만든 알림 표는 커밋 `0fb58dee`의 이 파일,
옛 알림 원본 JSON은 커밋 `b794a7ea`의 `ops/datadog/backup-2026-11-12/`에 있다. 지금 알림은 이 폴더의 JSON과 위 "2026-11-17 ECS 전환" 표가 기준이다.

## 아직 데이터가 안 들어오는 지표(2026-11-17)

- `aws.natgateway.*`: 2026-11-17 13:30쯤 AWS 연동에 NAT Gateway를 켰다. 그때는 ECS가 꺼져 NAT가 없었으므로, 다음 `on=true` 때
  지표가 들어오는지 확인한다. 들어오기 전까지 `infra-nat-errors`는 `default_zero` 때문에 정상으로 보인다.
- `datadog.agent.check_status`: Agent가 이 서비스 체크를 기본으로 보내지 않아 `ecs-agent-check-degraded`가 늘 No Data였다.
  데몬 Agent와 점검 전용 Agent에 `DD_INTEGRATION_CHECK_STATUS_ENABLED=true`를 넣었고(`ops/terraform/ecs.tf`, `datadog-checks.tf`),
  다음 `apply` 뒤부터 들어온다.
- `ticket_queue_api.*`: Core만 재는 동안 queue-api 서비스 개수가 0이다. `queue-api-5xx`는 그동안 정상으로 보인다.
- `redis.*`·`postgresql.*`: RDS·Redis 점검 전용 에이전트(E-12-5)를 `ops/terraform/datadog-checks.tf`로 더했지만 아직 띄우지 않았다(다음 `on=true`). Redis 알림은 ElastiCache 지표로 바꿨고, 이 지표를 쓰는 알림은 없다.
