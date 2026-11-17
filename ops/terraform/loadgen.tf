# 부하 발생기 EC2(ticket-load-test, c6i.xlarge, 공개 서브넷 2d) 켜짐 상태만 맞춘다. 서버 자체는 Terraform 밖이다.
# Core 측정은 1대, queue·함께 측정은 3대(2026-11-17). 0이면 모두 끈다. on과 따로 정한다.
variable "loadgen_count" {
  description = "켤 부하 발생기 수(0~3). Core 측정 1, queue·함께 측정 3."
  type        = number
  default     = 0

  validation {
    condition     = var.loadgen_count >= 0 && var.loadgen_count <= 3
    error_message = "loadgen_count는 0~3이다."
  }
}

locals {
  # 앞에서부터 켠다. 첫 번째가 Core 측정에 쓰던 서버(Datadog 호스트 loadgen-1로 추정)다.
  loadgens = ["i-0cca342702bf7b854", "i-0df3099600fdfac6b", "i-07b0b75417ebb435b"]
}

resource "aws_ec2_instance_state" "loadgen" {
  count       = length(local.loadgens)
  instance_id = local.loadgens[count.index]
  state       = count.index < var.loadgen_count ? "running" : "stopped"
}

# 공인 IP는 켤 때마다 바뀐다. 상태를 바꾼 뒤에 읽는다.
data "aws_instance" "loadgen" {
  count       = var.loadgen_count
  instance_id = local.loadgens[count.index]
  depends_on  = [aws_ec2_instance_state.loadgen]
}
