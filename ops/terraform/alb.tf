# 대상 그룹은 무료라 늘 남긴다. 태스크 IP를 ECS가 등록·해제한다.
locals {
  target_groups = {
    core  = { name = "ticket-core-tg", port = 8080, path = "/actuator/health/readiness", matcher = "200" }
    queue = { name = "ticket-queue-tg", port = 8090, path = "/actuator/health", matcher = "200" }
    fe    = { name = "ticket-fe-tg", port = 3000, path = "/", matcher = "200-399" } # 첫 화면이 리디렉션일 수 있다
  }
}

resource "aws_lb_target_group" "this" {
  for_each = local.target_groups

  name                 = each.value.name
  port                 = each.value.port
  protocol             = "HTTP"
  protocol_version     = "HTTP1"
  target_type          = "ip"
  vpc_id               = local.vpc_id
  deregistration_delay = 40 # 기본 300초는 배포를 쓸데없이 늦춘다(D1-2)

  health_check {
    path                = each.value.path
    matcher             = each.value.matcher
    port                = "traffic-port"
    protocol            = "HTTP"
    healthy_threshold   = 5
    unhealthy_threshold = 2
  }
}

# 💰 on=false면 ALB와 리스너·규칙을 지운다.
resource "aws_lb" "this" {
  count = local.on

  name               = "ticket-alb"
  load_balancer_type = "application"
  internal           = false
  security_groups    = [aws_security_group.alb.id]
  subnets            = [local.public_subnet_2a, local.public_subnet_2c]

  # 요청마다 응답 시간·대상·상태 코드를 남긴다(E-12). 측정 중 ALB 단계 지연·오류를 나중에 본다.
  access_logs {
    bucket  = aws_s3_bucket.alb_logs.id
    enabled = true
  }

  depends_on = [aws_s3_bucket_policy.alb_logs]
}

resource "aws_lb_listener" "https" {
  count = local.on

  load_balancer_arn = aws_lb.this[0].arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-Res-PQ-2025-09"
  certificate_arn   = local.acm_certificate_arn

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this["fe"].arn
    forward {
      target_group {
        arn    = aws_lb_target_group.this["fe"].arn
        weight = 1
      }
      stickiness {
        enabled  = false
        duration = 3600
      }
    }
  }
}

resource "aws_lb_listener" "http" {
  count = local.on

  load_balancer_arn = aws_lb.this[0].arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = "redirect"
    redirect {
      protocol    = "HTTPS"
      port        = "443"
      status_code = "HTTP_301"
    }
  }
}

# nginx의 location 설정과 queue 서버의 별도 주소를 ALB 하나로 합친다(E-9, E-10).
resource "aws_lb_listener_rule" "queue_host" {
  count = local.on

  listener_arn = aws_lb_listener.https[0].arn
  priority     = 10

  condition {
    host_header {
      values = ["queue.oneticket.site", "queue-state.oneticket.site"]
    }
  }
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this["queue"].arn
  }
}

resource "aws_lb_listener_rule" "health" {
  count = local.on

  listener_arn = aws_lb_listener.https[0].arn
  priority     = 20

  condition {
    path_pattern {
      values = ["/health"]
    }
  }
  action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      message_body = "ok"
      status_code  = "200"
    }
  }
}

resource "aws_lb_listener_rule" "core_api" {
  count = local.on

  listener_arn = aws_lb_listener.https[0].arn
  priority     = 30

  condition {
    path_pattern {
      values = ["/api/*", "/ws", "/ws/*"]
    }
  }
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this["core"].arn
  }
}
