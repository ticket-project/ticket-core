# ALB 접근 로그 버킷(E-12, 7일 보관). 꺼 둘 때도 남긴다. 비어 있으면 요금이 거의 없다.
resource "aws_s3_bucket" "alb_logs" {
  bucket = "ticket-alb-logs-${local.account_id}"
}

resource "aws_s3_bucket_public_access_block" "alb_logs" {
  bucket                  = aws_s3_bucket.alb_logs.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "alb_logs" {
  bucket = aws_s3_bucket.alb_logs.id

  rule {
    id     = "expire-7d"
    status = "Enabled"
    filter {}
    expiration {
      days = 7
    }
  }
}

# 서울 리전은 2022-08 이전 리전이라 ELB 서비스 계정(600734575887)에 쓰기를 준다.
resource "aws_s3_bucket_policy" "alb_logs" {
  bucket = aws_s3_bucket.alb_logs.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { AWS = "arn:aws:iam::600734575887:root" }
      Action    = "s3:PutObject"
      Resource  = "${aws_s3_bucket.alb_logs.arn}/AWSLogs/${local.account_id}/*"
    }]
  })
}

# ECR 이미지를 올릴 때 기본 취약점 검사를 한다(E-11-1, 무료). 저장소 3개는 Terraform 밖이라 레지스트리 설정으로 건다.
resource "aws_ecr_registry_scanning_configuration" "this" {
  scan_type = "BASIC"

  rule {
    scan_frequency = "SCAN_ON_PUSH"
    repository_filter {
      filter      = "*"
      filter_type = "WILDCARD"
    }
  }
}
