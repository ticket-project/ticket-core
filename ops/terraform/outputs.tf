output "alb_dns_name" {
  description = "Cloudflare에서 oneticket.site·queue·queue-state CNAME 대상으로 쓴다. 켤 때마다 바뀔 수 있다."
  value       = one(aws_lb.this[*].dns_name)
}

output "redis_hosts" {
  value = { for k, v in aws_elasticache_replication_group.this : k => v.primary_endpoint_address }
}
