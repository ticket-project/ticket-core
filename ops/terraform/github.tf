# GitHub Actions가 영구 키 없이 배포 역할을 빌린다(E-11-3). 무료라 꺼 둘 때도 남긴다.
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

locals {
  # 저장소마다 자기 ECR 저장소·ECS 서비스·실행 역할만 다룬다.
  deploy_roles = {
    core = {
      name     = "ticket-core-deploy"
      repo     = "ticket-project/ticket-core"
      ecr      = ["ticket-be"]
      services = ["ticket-be"]
      exec     = ["core"]
    }
    queue = {
      name     = "ticket-queue-deploy"
      repo     = "ticket-project/ticket-queue"
      ecr      = ["ticket-queue-api", "ticket-queue-scheduler"]
      services = ["ticket-queue-api", "ticket-queue-scheduler"]
      exec     = ["queue", "scheduler"]
    }
  }
}

resource "aws_iam_role" "deploy" {
  for_each = local.deploy_roles

  name        = each.value.name
  description = "GitHub Actions deploy for ${each.value.repo} (master only)"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "sts:AssumeRoleWithWebIdentity"
      Principal = { Federated = aws_iam_openid_connect_provider.github.arn }
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          # 와일드카드 없이 master 브랜치 실행만 받는다.
          "token.actions.githubusercontent.com:sub" = "repo:${each.value.repo}:ref:refs/heads/master"
        }
      }
    }]
  })
}

resource "aws_iam_role_policy" "deploy" {
  for_each = local.deploy_roles

  name = "deploy"
  role = aws_iam_role.deploy[each.key].name
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      # 로그인 토큰과 태스크 정의 등록·조회는 자원 단위로 좁힐 수 없다.
      { Effect = "Allow", Action = ["ecr:GetAuthorizationToken", "ecs:RegisterTaskDefinition", "ecs:DescribeTaskDefinition"], Resource = "*" },
      {
        Effect = "Allow"
        Action = [
          "ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer",
          "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload", "ecr:PutImage",
        ]
        Resource = [for r in each.value.ecr : "arn:aws:ecr:${local.region}:${local.account_id}:repository/${r}"]
      },
      {
        Effect   = "Allow"
        Action   = ["ecs:UpdateService", "ecs:DescribeServices"]
        Resource = [for s in each.value.services : "arn:aws:ecs:${local.region}:${local.account_id}:service/ticket/${s}"]
      },
      {
        Effect    = "Allow"
        Action    = "iam:PassRole"
        Resource  = [for e in each.value.exec : aws_iam_role.exec[e].arn]
        Condition = { StringEquals = { "iam:PassedToService" = "ecs-tasks.amazonaws.com" } }
      },
    ]
  })
}
