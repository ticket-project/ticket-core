resource "aws_ecs_cluster" "this" {
  name = "ticket"

  configuration {
    execute_command_configuration {
      logging = "DEFAULT"
    }
  }

  # 유료. 컨테이너 지표는 Datadog이 모은다(E-12-8).
  setting {
    name  = "containerInsights"
    value = "disabled"
  }
}

locals {
  # ECS 최적화 Amazon Linux 2023(x86_64). 바꾸면 다음에 뜨는 서버부터 새 이미지를 쓴다.
  ecs_ami = "ami-0a37f9a9359953877"

  # 컨테이너 안의 Datadog 에이전트가 서버 태그(role)를 읽게 한다. 컨테이너를 한 번 더 거치므로 홉 2.
  ecs_hosts = {
    measure = { name = "ECSLaunchTemplate_XWU8fW2ff21w", description = "F-2 key, role=measure, IMDS tags, hop 2", type = "c6i.large" }
    misc    = { name = "ticket-misc-lt", description = "F-3 misc t3.small", type = "t3.small" }
  }
}

# measure: Core·queue-api(측정 대상). misc: FE·queue-scheduler(측정 대상이 아니라 크레딧형 t3도 괜찮다).
# measure 이름은 처음 콘솔(CloudFormation)이 만든 것을 그대로 쓴다.
resource "aws_launch_template" "this" {
  for_each = local.ecs_hosts

  name          = each.value.name
  description   = each.value.description
  image_id      = local.ecs_ami
  instance_type = each.value.type
  key_name      = "ticket-test-key-01"
  user_data     = base64encode(templatefile("${path.module}/ecs-user-data.sh.tftpl", { role = each.key }))

  iam_instance_profile {
    arn = aws_iam_instance_profile.ecs_instance.arn
  }

  metadata_options {
    http_endpoint               = "enabled"
    http_put_response_hop_limit = 2
    instance_metadata_tags      = "enabled"
  }

  network_interfaces {
    associate_public_ip_address = false
    delete_on_termination       = true
    security_groups             = [aws_security_group.ecs_host.id]
  }

  tag_specifications {
    resource_type = "instance"
    tags          = { role = each.key }
  }
}

locals {
  # 최대는 상한일 뿐이라 띄우지 않으면 요금이 없다(2026-11-17).
  # measure: c6i.large 한 대에 큰 태스크(Core 또는 queue-api, CPU 1792) 하나라 서버 수 = 큰 태스크 수. Core 최대 4대(D3-2).
  #   queue까지 같이 재며 Core를 4대로 띄우려면 5로 올린다. 꽉 찬 채로 켜 두고 배포하면 새 태스크 자리가 없어 배포가 멈춘다.
  # misc: t3.small은 네트워크 카드 한도로 awsvpc 태스크 2개(FE, scheduler)뿐이라, 켠 채 배포할 자리로 한 대를 더 둔다.
  asgs = {
    measure = { name = "Infra-ECS-Cluster-ticket-346d34a0-ECSAutoScalingGroup-XUklsp2xX6uQ", max = 4, instance_name = "ECS Instance - ticket" }
    misc    = { name = "ticket-misc-asg", max = 2, instance_name = "ECS Instance - ticket-misc" }
  }
  capacity_providers = {
    measure = "Infra-ECS-Cluster-ticket-346d34a0-AsgCapacityProvider-nneUrDhKfJdK"
    misc    = "ticket-misc-cp"
  }
}

# 서버 대수는 용량 공급자가 정한다. 태스크가 0이면 서버도 0대로 줄인다.
resource "aws_autoscaling_group" "this" {
  for_each = local.asgs

  name                      = each.value.name
  min_size                  = 0
  max_size                  = each.value.max
  vpc_zone_identifier       = [aws_subnet.private_2c.id]
  protect_from_scale_in     = true
  health_check_grace_period = 0

  # 원하는·실행 중 서버 수를 CloudWatch로 낸다(무료). Datadog AWS 연동의 Auto Scaling이 읽는다(E-12-8).
  metrics_granularity = "1Minute"
  enabled_metrics     = ["GroupDesiredCapacity", "GroupInServiceInstances", "GroupPendingInstances", "GroupTotalInstances"]

  launch_template {
    id      = aws_launch_template.this[each.key].id
    version = "$Default"
  }

  tag {
    key                 = "AmazonECSManaged"
    value               = ""
    propagate_at_launch = true
  }
  tag {
    key                 = "Name"
    value               = each.value.instance_name
    propagate_at_launch = true
  }

  lifecycle {
    ignore_changes = [desired_capacity]
  }
}

# 끌 때 ECS 서버를 0대로 줄인다(`ecs-drain.ps1`, 이 리소스가 지워질 때 돈다).
# Terraform은 NAT 경로·NAT를 서비스 개수 변경보다 먼저 지웠다(2026-11-18 끄기 로그). NAT가 없으면 ECS 에이전트가 ECS API와
# 끊겨(agentConnected=false) ECS가 서버를 비우지도, 축소 보호를 풀지도 못해 서버가 남았다(11-16·17·18 세 번, 학습 기록 L-15).
# 끌 때는 태스크를 옮길 곳이 없으니 ECS 드레인을 기다리지 않는다. 스크립트가 서비스 0 → 축소 보호 해제·원하는 수 0 →
# 종료 대기 훅을 직접 CONTINUE로 넘긴다. ECS와 통신하지 않으므로 NAT와 순서를 맞출 필요가 없다.
# 스크립트는 Windows PowerShell로 돈다(Terraform을 이 PC에서 돌린다, README).
resource "terraform_data" "ecs_drain" {
  count = local.on

  input = {
    script   = "${path.module}/ecs-drain.ps1"
    region   = local.region
    cluster  = aws_ecs_cluster.this.name
    services = join(",", concat([for s in local.services : s.name], ["datadog-checks"]))
    asgs     = join(",", [for g in local.asgs : g.name])
  }

  provisioner "local-exec" {
    when    = destroy
    command = "powershell -NoProfile -ExecutionPolicy Bypass -File ${self.input.script} -Region ${self.input.region} -Cluster ${self.input.cluster} -Services ${self.input.services} -Asgs ${self.input.asgs}"
  }
}

resource "aws_ecs_capacity_provider" "this" {
  for_each = local.capacity_providers

  name = each.value

  auto_scaling_group_provider {
    auto_scaling_group_arn         = aws_autoscaling_group.this[each.key].arn
    managed_termination_protection = "ENABLED"

    managed_scaling {
      status                    = "ENABLED"
      target_capacity           = 100
      minimum_scaling_step_size = 1
      maximum_scaling_step_size = 10000
      instance_warmup_period    = 300
    }
  }
}

resource "aws_ecs_cluster_capacity_providers" "this" {
  cluster_name       = aws_ecs_cluster.this.name
  capacity_providers = ["FARGATE", "FARGATE_SPOT", aws_ecs_capacity_provider.this["measure"].name, aws_ecs_capacity_provider.this["misc"].name]

  default_capacity_provider_strategy {
    capacity_provider = aws_ecs_capacity_provider.this["measure"].name
    weight            = 1
    base              = 0
  }
}

# 태스크 정의의 내용(이미지·환경 변수)은 앱 저장소가 정한다(E-11-4). Terraform은 자리와 개수, 켤 때 어느 버전을 띄울지만 맡는다.
locals {
  services = {
    queue_scheduler = {
      name = "ticket-queue-scheduler", count = 1, cp = "misc",
      sg   = aws_security_group.scheduler_task.id, lb = [], grace = null
    }
    queue_api = {
      name = "ticket-queue-api", count = var.queue_api_count, cp = "measure",
      sg   = aws_security_group.queue_task.id, lb = [{ tg = aws_lb_target_group.this["queue"].arn, port = 8090 }], grace = 120
    }
    core = {
      name = "ticket-be", count = var.core_count - (var.core_canary ? 1 : 0), cp = "measure",
      sg   = aws_security_group.core_task.id, lb = [{ tg = aws_lb_target_group.this["core"].arn, port = 8080 }], grace = 180
    }
    fe = {
      name = "ticket-fe", count = 1, cp = "misc",
      sg   = aws_security_group.fe_task.id, lb = [{ tg = aws_lb_target_group.this["fe"].arn, port = 3000 }], grace = 60
    }
  }
}

# 배포 workflow는 꺼져 있으면(개수 0) 태스크 정의만 등록한다. ALB가 없는 동안 AWS가 서비스 갱신을 거절해서다.
# 그래서 켤 때 Terraform이 서비스를 이름별 최신 태스크 정의로 맞추고, 꺼 둘 때는 지금 버전을 그대로 둔다.
# ponytail: 회로 차단기가 되돌린 뒤 켜거나 개수를 바꾸면 되돌린 실패 버전을 다시 고른다. 그때는 실패 버전을
# 등록 해제(deregister-task-definition)하고 다시 apply한다.
data "aws_ecs_task_definition" "latest" {
  for_each        = local.services
  task_definition = each.value.name
}

data "aws_ecs_service" "current" {
  for_each     = local.services
  service_name = each.value.name
  cluster_arn  = aws_ecs_cluster.this.arn
}

resource "aws_ecs_service" "app" {
  for_each = local.services

  name    = each.value.name
  cluster = aws_ecs_cluster.this.arn
  # 상태에는 "이름:버전"으로 남아 있어 같은 표기로 비교한다. 전체 ARN을 넣으면 값이 같아도 매번 갱신하려 든다.
  task_definition                    = var.on ? "${data.aws_ecs_task_definition.latest[each.key].family}:${data.aws_ecs_task_definition.latest[each.key].revision}" : element(split("/", data.aws_ecs_service.current[each.key].task_definition), 1)
  desired_count                      = var.on ? each.value.count : 0
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  health_check_grace_period_seconds  = each.value.grace
  availability_zone_rebalancing      = "ENABLED"

  capacity_provider_strategy {
    capacity_provider = aws_ecs_capacity_provider.this[each.value.cp].name
    weight            = 1
  }

  network_configuration {
    subnets          = [aws_subnet.private_2c.id]
    security_groups  = [each.value.sg]
    assign_public_ip = false
  }

  dynamic "load_balancer" {
    for_each = each.value.lb
    content {
      target_group_arn = load_balancer.value.tg
      container_name   = each.value.name
      container_port   = load_balancer.value.port
    }
  }

  # 새 태스크가 계속 정상이 안 되면 직전 태스크 정의로 되돌린다(E-11-5).
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  # 켤 때 태스크가 처음부터 뜰 수 있게 된 뒤에 서비스를 바꾼다.
  # - 리스너·규칙: 대상 그룹이 ALB에 붙기 전에 바꾸면 AWS가 거절한다.
  # - NAT 경로: 이미지(ECR)·비밀값(SSM)을 받는 길이다. 서버가 ECS에 등록하는 길이기도 하다.
  # - REDIS_HOST: 태스크가 시작할 때 SSM에서 읽는다. Redis가 다 만들어진 뒤에야 생겨서, 먼저 바꾸면 태스크가
  #   "invalid parameters"로 시작하지 못한다(2026-11-17 15:01). 실패가 쌓이면 회로 차단기가 옛 버전으로 되돌린다.
  # - RDS 켜짐: Core는 시작할 때 DB에 붙지 못하면 죽는다. 서비스 하나에만 걸 수 없어 queue·FE도 같이 기다린다.
  # 끌 때는 RDS 정지를 요청한 뒤(완료는 기다리지 않음) 서비스가 0이 된다. readiness가 DB를 보지 않아 그사이 태스크가 교체되지는 않는다.
  depends_on = [
    aws_lb_listener.https, aws_lb_listener_rule.core_api, aws_lb_listener_rule.queue_host, aws_route.private_internet,
    aws_ssm_parameter.redis_host, terraform_data.core_db_state,
  ]
}

# 두 버전 동시 비교용 Core 한 대(docs/plans/core-cpu-ab-plan.md P1). 기본 Core와 같은 대상 그룹에 붙어 요청을 반씩 받는다.
# 켤 때만 만든다. ALB에 붙지 않은 대상 그룹으로는 AWS가 서비스를 만들지 않는다.
# 띄울 버전은 scripts/ab-deploy.sh가 정하므로(태스크 정의 ticket-be-ab) 처음 만들 때 말고는 버전을 건드리지 않는다.
# 제자리 배포(최소 0%, 최대 100%)라 다시 띄워도 같은 서버에 뜬다. 서버가 바뀌면 그날 잰 서버 차이를 쓸 수 없다.
resource "aws_ecs_service" "core_canary" {
  count = var.on && var.core_canary ? 1 : 0

  name                               = "ticket-be-canary"
  cluster                            = aws_ecs_cluster.this.arn
  task_definition                    = "${data.aws_ecs_task_definition.latest["core"].family}:${data.aws_ecs_task_definition.latest["core"].revision}"
  desired_count                      = 1
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100
  health_check_grace_period_seconds  = local.services.core.grace

  capacity_provider_strategy {
    capacity_provider = aws_ecs_capacity_provider.this["measure"].name
    weight            = 1
  }

  network_configuration {
    subnets          = [aws_subnet.private_2c.id]
    security_groups  = [aws_security_group.core_task.id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.this["core"].arn
    container_name   = local.services.core.name
    container_port   = 8080
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    ignore_changes = [task_definition]
    precondition {
      condition     = var.core_count >= 2
      error_message = "core_canary는 core_count가 2 이상일 때만 켠다. 한 대를 비교용으로 옮긴다."
    }
  }

  depends_on = [aws_ecs_service.app]
}

# 데몬 Agent. 처음엔 콘솔로 등록했고(docs/plans/ecs-manual-setup.md, 1번 버전) 2026-11-17부터 Terraform이 맡는다.
# 꺼 둘 때도 남겨 둔다(태스크 정의는 요금이 없다).
resource "aws_ecs_task_definition" "datadog_agent" {
  family                   = "datadog-agent"
  network_mode             = "bridge"
  requires_compatibilities = ["EC2"]
  execution_role_arn       = aws_iam_role.exec["dd"].arn

  container_definitions = jsonencode([{
    name      = "datadog-agent"
    image     = "public.ecr.aws/datadog/agent:7"
    cpu       = 100
    memory    = 512
    essential = true
    environment = [
      { name = "DD_APM_RECEIVER_SOCKET", value = "/var/run/datadog/apm.socket" },
      { name = "DD_SITE", value = "us5.datadoghq.com" },
      { name = "DD_LOGS_CONFIG_DOCKER_CONTAINER_USE_FILE", value = "true" },
      { name = "DD_COLLECT_EC2_TAGS", value = "true" },
      { name = "DD_PROCESS_AGENT_ENABLED", value = "false" },
      { name = "DD_APM_ENABLED", value = "true" },
      { name = "DD_ENV", value = "prod" },
      { name = "DD_LOGS_ENABLED", value = "true" },
      { name = "DD_DOGSTATSD_SOCKET", value = "/var/run/datadog/dsd.socket" },
      { name = "DD_LOGS_CONFIG_CONTAINER_COLLECT_ALL", value = "true" },
      { name = "DD_CONTAINER_EXCLUDE_LOGS", value = "name:datadog-agent" },
      { name = "DD_COLLECT_EC2_TAGS_USE_IMDS", value = "true" },
      # 체크마다 datadog.agent.check_status를 보낸다. Agent 기본값은 꺼짐이라 "[ecs] Datadog Agent 체크 실패" 알림이 늘 No Data였다.
      { name = "DD_INTEGRATION_CHECK_STATUS_ENABLED", value = "true" },
    ]
    mountPoints = [
      { sourceVolume = "docker_sock", containerPath = "/var/run/docker.sock", readOnly = true },
      { sourceVolume = "proc", containerPath = "/host/proc", readOnly = true },
      { sourceVolume = "cgroup", containerPath = "/host/sys/fs/cgroup", readOnly = true },
      { sourceVolume = "dd-sockets", containerPath = "/var/run/datadog", readOnly = false },
      { sourceVolume = "docker_logs", containerPath = "/var/lib/docker/containers", readOnly = true },
      { sourceVolume = "dd-run", containerPath = "/opt/datadog-agent/run", readOnly = false },
      # 빈 폴더로 docker 체크를 끈다. 컨테이너 지표는 ECS 체크가 모은다.
      { sourceVolume = "empty-docker-check", containerPath = "/etc/datadog-agent/conf.d/docker.d", readOnly = true },
    ]
    secrets = [
      { name = "DD_API_KEY", valueFrom = "arn:aws:ssm:${local.region}:${local.account_id}:parameter/ticket/prod/datadog/DD_API_KEY" },
    ]
  }])

  dynamic "volume" {
    for_each = {
      docker_sock        = "/var/run/docker.sock"
      proc               = "/proc/"
      cgroup             = "/sys/fs/cgroup/"
      dd-sockets         = "/var/run/datadog"
      docker_logs        = "/var/lib/docker/containers"
      dd-run             = "/opt/datadog-agent/run"
      empty-docker-check = "/opt/datadog-agent/empty-docker.d"
    }
    content {
      name      = volume.key
      host_path = volume.value
    }
  }
}

# 서버마다 하나. on=false면 서비스를 지운다. 데몬 태스크가 남으면 용량 공급자가 서버를 0대로 줄이지 않는다(2026-11-16 확인).
resource "aws_ecs_service" "datadog_agent" {
  count = local.on

  name                               = "datadog-agent"
  cluster                            = aws_ecs_cluster.this.arn
  task_definition                    = aws_ecs_task_definition.datadog_agent.arn
  launch_type                        = "EC2"
  scheduling_strategy                = "DAEMON"
  deployment_maximum_percent         = 100
  deployment_minimum_healthy_percent = 0
}
