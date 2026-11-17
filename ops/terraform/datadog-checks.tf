# RDS·Redis 점검 전용 Datadog 에이전트(E-12-5). 데몬 에이전트에 점검을 넣으면 서버 수만큼 RDS·Redis에 붙어 지표가 겹친다.
# 기타용 서버(misc)에 하나만 띄운다. bridge 네트워크라 네트워크 카드(ENI)를 쓰지 않고 서버 보안 그룹(ecs_host)으로 나간다.
# 시작 명령(datadog-checks.sh)이 서버 기본 체크를 지우고 postgres·redisdb 설정만 쓴다.

data "aws_db_instance" "core" {
  db_instance_identifier = local.rds_identifier
}

# postgres 점검 비밀번호(11/12에 만든 읽기 전용 `datadog` 계정)는 사람이 SSM SecureString으로 넣는다. 없으면 Redis 점검만 돈다.
# 이름만 쓰므로 복호화하지 않는다.
data "aws_ssm_parameters_by_path" "datadog" {
  path            = "/ticket/prod/datadog"
  with_decryption = false
}

locals {
  dd_pg_password = "/ticket/prod/datadog/POSTGRES_PASSWORD"
  dd_secrets = concat(
    [{ name = "DD_API_KEY", valueFrom = "arn:aws:ssm:${local.region}:${local.account_id}:parameter/ticket/prod/datadog/DD_API_KEY" }],
    contains(data.aws_ssm_parameters_by_path.datadog.names, local.dd_pg_password)
    ? [{ name = "DD_PG_PASSWORD", valueFrom = "arn:aws:ssm:${local.region}:${local.account_id}:parameter${local.dd_pg_password}" }] : [],
  )
}

# Redis 주소가 켤 때마다 새로 생기므로 켤 때 만들고 끌 때 지운다(태스크 정의는 요금이 없다).
resource "aws_ecs_task_definition" "datadog_checks" {
  count = local.on

  family                   = "datadog-checks"
  network_mode             = "bridge"
  requires_compatibilities = ["EC2"]
  execution_role_arn       = aws_iam_role.exec["dd"].arn

  container_definitions = jsonencode([{
    name              = "datadog-checks"
    image             = "public.ecr.aws/datadog/agent:7"
    cpu               = 100
    memory            = 512
    memoryReservation = 256
    essential         = true
    command           = ["bash", "-c", file("${path.module}/datadog-checks.sh")]
    environment = [
      { name = "DD_SITE", value = "us5.datadoghq.com" },
      { name = "DD_ENV", value = "prod" },
      { name = "DD_APM_ENABLED", value = "false" },
      { name = "DD_LOGS_ENABLED", value = "false" },
      { name = "DD_PROCESS_AGENT_ENABLED", value = "false" },
      { name = "DD_INTEGRATION_CHECK_STATUS_ENABLED", value = "true" },
      { name = "CORE_REDIS_HOST", value = aws_elasticache_replication_group.this["core"].primary_endpoint_address },
      { name = "QUEUE_REDIS_HOST", value = aws_elasticache_replication_group.this["queue"].primary_endpoint_address },
      { name = "DD_PG_HOST", value = data.aws_db_instance.core.address },
    ]
    secrets = local.dd_secrets
    logConfiguration = {
      logDriver = "json-file"
      options   = { "max-size" = "10m", "max-file" = "3" }
    }
  }])
}

resource "aws_ecs_service" "datadog_checks" {
  count = local.on

  name                               = "datadog-checks"
  cluster                            = aws_ecs_cluster.this.arn
  task_definition                    = aws_ecs_task_definition.datadog_checks[0].arn
  desired_count                      = 1
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100

  capacity_provider_strategy {
    capacity_provider = aws_ecs_capacity_provider.this["misc"].name
    weight            = 1
  }

  # 이미지를 받고 Datadog에 보내려면 NAT 경로가 있어야 한다.
  depends_on = [aws_route.private_internet]
}
