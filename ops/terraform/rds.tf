# RDS 자체(생성·삭제)는 Terraform 밖이다. 끌 때 데이터째 지워지면 안 된다(E-4).
# 여기서는 이미 있는 RDS의 켜짐·중지만 바꾼다. on이 바뀌면 다시 만들어지며 AWS CLI를 한 번 부른다.
#
# aws_rds_instance_state를 쓰지 않는 이유: provider(6.73, main도 같음)가 상태를 바꾸기 전에 먼저 available을 기다려서,
# 멈춘 RDS를 켜려 하면 StartDBInstance를 보내지도 못하고 "unexpected state 'stopped'"로 실패한다
# (hashicorp/terraform-provider-aws#40785, 2026-11-17·18 두 번 확인, CloudTrail에 Terraform의 StartDBInstance 없음).
#
# 명령은 하나씩 따로 둔다. cmd는 `A || B && C`를 `A || (B && C)`로 읽어 sh와 다르다(2026-11-18 확인).
# 1) 켜기·정지 요청. 이미 그 상태면 AWS가 오류를 내는데, 원하는 상태라는 뜻이라 넘어간다(on_failure = continue).
# 2) 켤 때는 available까지 기다린다(서비스가 이 리소스를 기다린다, ecs.tf). 끌 때는 상태만 찍는다.
resource "terraform_data" "core_db_state" {
  triggers_replace = var.on

  provisioner "local-exec" {
    command    = "aws rds ${var.on ? "start" : "stop"}-db-instance --region ${local.region} --db-instance-identifier ${local.rds_identifier} --query DBInstance.DBInstanceStatus --output text"
    on_failure = continue
  }

  provisioner "local-exec" {
    command = var.on ? "aws rds wait db-instance-available --region ${local.region} --db-instance-identifier ${local.rds_identifier}" : "aws rds describe-db-instances --region ${local.region} --db-instance-identifier ${local.rds_identifier} --query DBInstances[0].DBInstanceStatus --output text"
  }
}

# 옛 리소스는 state에서만 뺀다. destroy 동작이 없는 리소스라 RDS는 그대로다.
removed {
  from = aws_rds_instance_state.core_db

  lifecycle {
    destroy = false
  }
}
