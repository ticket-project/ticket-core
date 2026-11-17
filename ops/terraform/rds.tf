# RDS 자체(생성·삭제)는 Terraform 밖이다. 끌 때 데이터째 지워지면 안 된다(E-4).
# 이 리소스는 이미 있는 RDS의 켜짐·중지 상태만 바꾼다. destroy해도 RDS를 중지하지 않으므로 끌 때는 on=false로 apply한다(E-3).
resource "aws_rds_instance_state" "core_db" {
  identifier = local.rds_identifier
  state      = var.on || var.db_relay ? "available" : "stopped" # DB 중계 서버로 볼 때도 켠다(dbrelay.tf)
}
