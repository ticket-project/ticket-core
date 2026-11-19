output "loadgen_ips" {
  description = "켠 부하 발생기 공인 IP(앞에서부터). 측정 도구의 -LoadHost ubuntu@<IP>에 쓴다."
  value       = data.aws_instance.loadgen[*].public_ip
}

output "db_relay_instance_id" {
  description = "DB 중계 서버 ID. aws ssm start-session --target <이 값>으로 RDS 포트 포워딩을 연다(README)."
  value       = aws_instance.db_relay.id
}

output "rds_endpoint" {
  value = data.aws_db_instance.core.address
}
