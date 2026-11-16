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
  description = "켰을 때 queue-api 태스크 수. SSM /ticket/prod/queue/QUEUE_TOKEN_SECRET을 넣기 전에는 0으로 둔다."
  type        = number
  default     = 0
}
