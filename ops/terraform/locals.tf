locals {
  region     = "ap-northeast-2"
  account_id = "850213989711"
  vpc_id     = "vpc-0e99d811a5f8e5ec2" # 기본 VPC. Terraform 밖

  public_subnet_2a = "subnet-03f489666eccdb93b" # 기본 VPC 공개 서브넷(ALB)
  public_subnet_2c = "subnet-006baf0a1a0e4ca6b" # 기본 VPC 공개 서브넷(ALB·NAT)

  loadgen_sg = "sg-04381054292d4314b" # 부하 발생기. Terraform 밖
  rds_sg     = "sg-0827ccfb2aa066121" # RDS(rds-ec2-1). Terraform 밖

  acm_certificate_arn = "arn:aws:acm:ap-northeast-2:850213989711:certificate/c2300275-fcdf-488c-a6e1-3a7564ca407f" # oneticket.site, *.oneticket.site
  rds_identifier      = "ticket-core-db"

  on = var.on ? 1 : 0
}
