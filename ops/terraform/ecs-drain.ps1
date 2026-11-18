# on=false apply runs this before the NAT route is destroyed (ecs.tf terraform_data.ecs_drain).
# Without NAT the ECS agents lose their path to the ECS API, so ECS can neither drain the servers nor
# lift managed scale-in protection, and the ASGs never reach zero (ticket learning log L-15, 2026-11-18).
# Order: services to 0 -> wait for their tasks to stop -> lift scale-in protection and set desired 0 ->
# wait until the ASGs are empty. The ECS managed draining hook finishes while the agents are still connected.
# ASCII only: Windows PowerShell 5.1 reads BOM-less files as ANSI.
param(
    [Parameter(Mandatory = $true)][string]$Region,
    [Parameter(Mandatory = $true)][string]$Cluster,
    [Parameter(Mandatory = $true)][string]$Services,
    [Parameter(Mandatory = $true)][string]$Asgs,
    [int]$TimeoutSeconds = 900
)
$ErrorActionPreference = "Stop"
function Invoke-Aws([string[]]$Arguments) {
    $out = & aws @Arguments --region $Region --output text
    if ($LASTEXITCODE -ne 0) { throw "aws $($Arguments -join ' ') failed ($LASTEXITCODE)" }
    $out
}
function Wait-Until([string]$What, [scriptblock]$Done) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while (-not (& $Done)) {
        if ((Get-Date) -gt $deadline) { throw "timed out after ${TimeoutSeconds}s waiting for $What" }
        Start-Sleep -Seconds 15
    }
    "$(Get-Date -Format HH:mm:ss) $What"
}

$serviceList = @($Services -split ',' | Where-Object { $_ })
$asgList = @($Asgs -split ',' | Where-Object { $_ })

foreach ($service in $serviceList) {
    $status = Invoke-Aws @("ecs", "describe-services", "--cluster", $Cluster, "--services", $service, "--query", "services[0].status")
    if ($status -eq "ACTIVE") { $null = Invoke-Aws @("ecs", "update-service", "--cluster", $Cluster, "--service", $service, "--desired-count", "0", "--query", "service.serviceName") }
}
Wait-Until "service tasks stopped" {
    $left = 0
    foreach ($service in $serviceList) {
        $tasks = Invoke-Aws @("ecs", "list-tasks", "--cluster", $Cluster, "--service-name", $service, "--query", "length(taskArns)")
        $left += [int]$tasks
    }
    $left -eq 0
}

foreach ($asg in $asgList) {
    $ids = @((Invoke-Aws @("autoscaling", "describe-auto-scaling-groups", "--auto-scaling-group-names", $asg, "--query", "AutoScalingGroups[0].Instances[].InstanceId")) -split '\s+' | Where-Object { $_ -and $_ -ne "None" })
    if ($ids.Count -gt 0) {
        $null = Invoke-Aws (@("autoscaling", "set-instance-protection", "--auto-scaling-group-name", $asg, "--no-protected-from-scale-in", "--instance-ids") + $ids)
    }
    $null = Invoke-Aws @("autoscaling", "update-auto-scaling-group", "--auto-scaling-group-name", $asg, "--desired-capacity", "0")
    "$asg desired 0, $($ids.Count) instance(s) leaving"
}
Wait-Until "auto scaling groups empty" {
    $left = 0
    foreach ($asg in $asgList) {
        $left += [int](Invoke-Aws @("autoscaling", "describe-auto-scaling-groups", "--auto-scaling-group-names", $asg, "--query", "length(AutoScalingGroups[0].Instances)"))
    }
    $left -eq 0
}
