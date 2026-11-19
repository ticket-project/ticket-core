variable "on" {
  description = "true면 측정 구성을 켠다(ALB·NAT·Redis 생성, 서비스 개수, RDS 시작). false면 요금 나가는 것만 지우고 나머지는 남긴다."
  type        = bool
}

variable "core_count" {
  description = "켰을 때 Core 태스크 수. 측정용 서버 한 대에 하나씩 들어간다(최대 4, queue-api와 합쳐 측정용 서버 최대 4대)."
  type        = number
  default     = 1
}

variable "core_canary" {
  description = "true면 core_count 중 한 대를 두 버전 동시 비교용 서비스 ticket-be-canary로 띄운다(docs/plans/core-cpu-ab-plan.md P1)."
  type        = bool
  default     = false
}

variable "queue_api_count" {
  description = "켰을 때 queue-api 태스크 수. Core만 재는 동안은 0이다(2026-11-17). queue까지 잴 때 1 이상을 준다."
  type        = number
  default     = 0
}
