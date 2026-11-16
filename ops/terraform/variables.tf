variable "on" {
  description = "true면 측정 구성을 켠다(ALB·NAT·Redis 생성, 서비스 개수, RDS 시작). false면 요금 나가는 것만 지우고 나머지는 남긴다."
  type        = bool
}

variable "core_count" {
  description = "켰을 때 Core 태스크 수. 측정용 서버 한 대에 하나씩 들어간다(최대 3)."
  type        = number
  default     = 1
}

variable "queue_api_count" {
  description = "켰을 때 queue-api 태스크 수."
  type        = number
  default     = 1
}

variable "redis_node_type" {
  description = "켰을 때 Core·queue ElastiCache 노드 종류. CPU 크레딧이 없는 종류라 측정 내내 성능이 같다. 짧은 기능 확인만 할 때는 cache.t4g.micro로 줄여 켤 수 있다."
  type        = string
  default     = "cache.m7g.large"
}
