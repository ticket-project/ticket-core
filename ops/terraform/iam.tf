locals {
  ssm_param_arn = "arn:aws:ssm:${local.region}:${local.account_id}:parameter/ticket/prod"

  # 실행 역할마다 자기 비밀값만 읽는다(E-7). scheduler는 API 비밀값을 받지 않는다.
  exec_roles = {
    core      = { name = "ticket-core-exec", ssm = ["${local.ssm_param_arn}/shared/*", "${local.ssm_param_arn}/core/*"] }
    queue     = { name = "ticket-queue-exec", ssm = ["${local.ssm_param_arn}/shared/*", "${local.ssm_param_arn}/queue/*"] }
    scheduler = { name = "ticket-scheduler-exec", ssm = ["${local.ssm_param_arn}/queue/REDIS_HOST"] }
    dd        = { name = "ticket-dd-exec", ssm = ["${local.ssm_param_arn}/datadog/*"] }
  }
}

resource "aws_iam_role" "ecs_instance" {
  name        = "ticket-ecs-instance-role"
  description = "Allows EC2 instances to call AWS services on your behalf."
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { Service = "ec2.amazonaws.com" } }]
  })
}

resource "aws_iam_role_policy_attachment" "ecs_instance_ecs" {
  role       = aws_iam_role.ecs_instance.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonEC2ContainerServiceforEC2Role"
}

resource "aws_iam_role_policy_attachment" "ecs_instance_ssm" {
  role       = aws_iam_role.ecs_instance.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "ecs_instance" {
  name = "ticket-ecs-instance-role"
  role = aws_iam_role.ecs_instance.name
}

resource "aws_iam_role" "exec" {
  for_each    = local.exec_roles
  name        = each.value.name
  description = "Allows ECS tasks to call AWS services on your behalf."
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { Service = "ecs-tasks.amazonaws.com" } }]
  })
}

resource "aws_iam_role_policy_attachment" "exec" {
  for_each   = local.exec_roles
  role       = aws_iam_role.exec[each.key].name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

resource "aws_iam_role_policy" "exec_ssm" {
  for_each = local.exec_roles
  name     = "ssm-read"
  role     = aws_iam_role.exec[each.key].name
  policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = ["ssm:GetParameters"], Resource = each.value.ssm }]
  })
}
