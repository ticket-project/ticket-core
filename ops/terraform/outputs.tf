output "alb_dns_name" {
  description = "켜면 Terraform이 oneticket.site·queue·queue-state CNAME을 이 주소로 바꾼다(dns.tf). 켤 때마다 바뀔 수 있다."
  value       = one(aws_lb.this[*].dns_name)
}

output "redis_hosts" {
  value = { for k, v in aws_elasticache_replication_group.this : k => v.primary_endpoint_address }
}

output "loadgen_ips" {
  description = "켠 부하 발생기 공인 IP(앞에서부터). 측정 도구의 -LoadHost ubuntu@<IP>에 쓴다."
  value       = data.aws_instance.loadgen[*].public_ip
}

output "db_relay_instance_id" {
  description = "DB 중계 서버 ID. aws ssm start-session --target <이 값>으로 RDS 포트 포워딩을 연다(README)."
  value       = one(aws_instance.db_relay[*].id)
}

output "rds_endpoint" {
  value = data.aws_db_instance.core.address
}
