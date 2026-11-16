resource "aws_elasticache_subnet_group" "this" {
  name        = "ticket-cache-subnets"
  description = " "
  subnet_ids  = [aws_subnet.private_2a.id, aws_subnet.private_2c.id]
}

# 메모리가 차면 키를 조용히 지우지 않고 쓰기를 거절한다. 좌석 선점이 지워지면 같은 좌석이 다시 팔린다(D1-4).
resource "aws_elasticache_parameter_group" "noeviction" {
  name        = "ticket-valkey-noeviction"
  description = "Valkey noeviction for seat locks"
  family      = "valkey9"

  parameter {
    name  = "maxmemory-policy"
    value = "noeviction"
  }
}

locals {
  redis = {
    core  = "ticket-core-redis"
    queue = "ticket-queue-redis"
  }
}

# 💰 on=false면 지운다. 데이터는 다음에 켤 때 새로 시작한다(E-6).
# 연습은 cache.t4g.micro. 측정할 때는 크레딧이 없는 종류(예: cache.m7g.large)로 바꾼다.
resource "aws_elasticache_replication_group" "this" {
  for_each = var.on ? local.redis : {}

  replication_group_id        = each.value
  description                 = "${each.value} (ECS manual setup)"
  engine                      = "valkey"
  engine_version              = "9.1"
  node_type                   = "cache.t4g.micro"
  num_cache_clusters          = 1
  port                        = 6379
  parameter_group_name        = aws_elasticache_parameter_group.noeviction.name
  subnet_group_name           = aws_elasticache_subnet_group.this.name
  security_group_ids          = [aws_security_group.redis.id]
  preferred_cache_cluster_azs = ["ap-northeast-2c"]
  automatic_failover_enabled  = false
  multi_az_enabled            = false
  transit_encryption_enabled  = false
  at_rest_encryption_enabled  = true
  snapshot_retention_limit    = 0
  maintenance_window          = "sun:18:00-sun:19:00"

  # 만들 때만 쓰이고 AWS가 돌려주지 않는다.
  lifecycle {
    ignore_changes = [preferred_cache_cluster_azs]
  }
}

# 태스크 정의는 주소 대신 이 SSM 이름을 읽는다. 새로 만들면 주소가 바뀔 수 있어서다(E-11-4).
resource "aws_ssm_parameter" "redis_host" {
  for_each = aws_elasticache_replication_group.this

  name  = "/ticket/prod/${each.key}/REDIS_HOST"
  type  = "String"
  value = each.value.primary_endpoint_address
}
