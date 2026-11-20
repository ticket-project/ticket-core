# 들어오는 규칙의 출처는 IP가 아니라 보안 그룹이다. 태스크 IP는 뜰 때마다 바뀐다.
# AWS 보안 그룹 설명에는 한글을 넣을 수 없다.

resource "aws_security_group" "alb" {
  name        = "ticket-alb-sg"
  description = "ALB public entry"
  vpc_id      = local.vpc_id

  ingress {
    from_port   = 80
    to_port     = 80
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  ingress {
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

# ECS 서버. 들어오는 길은 없고 접속은 Session Manager로 한다.
resource "aws_security_group" "ecs_host" {
  name        = "ticket-ecs-host-sg"
  description = "ECS host no inbound"
  vpc_id      = local.vpc_id

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "core_task" {
  name        = "ticket-core-task-sg"
  description = "Core task 8080"
  vpc_id      = local.vpc_id

  # ALB 요청, 서버의 Datadog 에이전트(/actuator/prometheus), 측정 도구의 Core 지표 읽기
  ingress {
    from_port       = 8080
    to_port         = 8080
    protocol        = "tcp"
    security_groups = [aws_security_group.alb.id, aws_security_group.ecs_host.id, local.loadgen_sg]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "queue_task" {
  name        = "ticket-queue-task-sg"
  description = "Queue task 8090"
  vpc_id      = local.vpc_id

  ingress {
    from_port       = 8090
    to_port         = 8090
    protocol        = "tcp"
    security_groups = [aws_security_group.alb.id, aws_security_group.ecs_host.id]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "scheduler_task" {
  name        = "ticket-scheduler-task-sg"
  description = "Scheduler task no inbound"
  vpc_id      = local.vpc_id

  # 외부 요청은 받지 않고, 서버의 Datadog 에이전트만 지표(8091)를 읽는다.
  ingress {
    description     = "Datadog agent scrape"
    from_port       = 8091
    to_port         = 8091
    protocol        = "tcp"
    security_groups = [aws_security_group.ecs_host.id]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "fe_task" {
  name        = "ticket-fe-task-sg"
  description = "FE task 3000"
  vpc_id      = local.vpc_id

  ingress {
    from_port       = 3000
    to_port         = 3000
    protocol        = "tcp"
    security_groups = [aws_security_group.alb.id]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

# Redis는 비밀번호 없이 이 규칙으로만 막는다(E-6).
resource "aws_security_group" "redis" {
  name        = "ticket-redis-sg"
  description = "Redis from tasks"
  vpc_id      = local.vpc_id

  # ecs_host: misc 서버의 점검 전용 Datadog 에이전트(bridge, E-12-5)
  ingress {
    from_port       = 6379
    to_port         = 6379
    protocol        = "tcp"
    security_groups = [aws_security_group.core_task.id, aws_security_group.queue_task.id, aws_security_group.scheduler_task.id, aws_security_group.ecs_host.id]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

# RDS 보안 그룹 자체는 Terraform 밖이고, 들어오는 규칙만 관리한다: Core 태스크·ECS 서버(여기), DB 중계 서버(dbrelay.tf).
resource "aws_vpc_security_group_ingress_rule" "rds_from_core" {
  security_group_id            = local.rds_sg
  referenced_security_group_id = aws_security_group.core_task.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

# 측정 도구가 misc 서버를 거치는 SSM 포트 포워딩으로 DB를 읽는다(읽기 전용 측정 계정). 접속하는 쪽이 중계 서버라 이 규칙이 필요하다.
resource "aws_vpc_security_group_ingress_rule" "rds_from_ecs_host" {
  security_group_id            = local.rds_sg
  referenced_security_group_id = aws_security_group.ecs_host.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}
