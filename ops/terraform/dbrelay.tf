# 운영 RDS를 이 PC에서 보는 SSM 포트 포워딩 중계 서버(2026-11-17). RDS는 공개 접속이 꺼져 있어 VPC 안의 서버를 거쳐야 한다.
# misc 서버도 중계가 되지만 ECS를 켤 때만 있다. 이 서버는 ECS를 끈 채 DB만 볼 때 쓴다. 열린 포트는 없고 SSM(IAM 권한)으로만 들어온다.
# NAT가 없을 때도 SSM 에이전트가 AWS에 닿게 공개 서브넷에 공인 IP로 둔다.
# 서버는 늘 하나 있고, 켜고 끄기는 사람이 EC2 콘솔에서 한다(사용자 결정 2026-11-17). Terraform은 켜짐 상태를 건드리지 않는다.
# 만든 직후에는 켜져 있으니 쓰지 않으면 콘솔에서 중지한다. 꺼 둔 동안은 디스크 8GB 요금(한 달 약 0.7달러)만 나간다.

# 최신 Amazon Linux 2023(arm64). SSM 에이전트가 들어 있다.
data "aws_ssm_parameter" "al2023_arm64" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

resource "aws_iam_role" "db_relay" {
  name        = "ticket-db-relay-role"
  description = "SSM port forwarding relay to RDS"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "sts:AssumeRole", Principal = { Service = "ec2.amazonaws.com" } }]
  })
}

resource "aws_iam_role_policy_attachment" "db_relay_ssm" {
  role       = aws_iam_role.db_relay.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "db_relay" {
  name = "ticket-db-relay-role"
  role = aws_iam_role.db_relay.name
}

resource "aws_security_group" "db_relay" {
  name        = "ticket-db-relay-sg"
  description = "DB relay no inbound"
  vpc_id      = local.vpc_id

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_vpc_security_group_ingress_rule" "rds_from_db_relay" {
  security_group_id            = local.rds_sg
  referenced_security_group_id = aws_security_group.db_relay.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

# 💰 t4g.nano 시간당 1센트 미만. 켜 둔 동안만 요금이 나간다.
resource "aws_instance" "db_relay" {
  ami                         = data.aws_ssm_parameter.al2023_arm64.value
  instance_type               = "t4g.nano"
  subnet_id                   = local.public_subnet_2c
  associate_public_ip_address = true
  vpc_security_group_ids      = [aws_security_group.db_relay.id]
  iam_instance_profile        = aws_iam_instance_profile.db_relay.name

  metadata_options {
    http_tokens = "required"
  }

  tags = { Name = "ticket-db-relay" }

  # 최신 AMI가 나올 때마다 서버를 다시 만들지 않는다. 지웠다 만들 때 새 AMI를 쓴다.
  # 중지하면 자동 공인 IP가 풀려 false로 읽히므로, 그때마다 교체하지 않게 무시한다(2026-11-18).
  lifecycle {
    ignore_changes = [ami, associate_public_ip_address]
  }
}
