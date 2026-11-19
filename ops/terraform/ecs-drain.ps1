# on=false apply runs this when terraform_data.ecs_drain is destroyed (ecs.tf).
# It empties the ECS auto scaling groups without waiting for ECS:
#   1. services to 0 (no wait), so ECS does not start replacement tasks and scale out again,
#   2. lift scale-in protection and set desired 0,
#   3. push the ECS managed draining lifecycle hook (Terminating:Wait) to CONTINUE ourselves.
# At shutdown there is nowhere to move tasks, so ECS draining adds nothing, and it needs the agents to reach
# the ECS API through NAT. Terraform deletes NAT before the services (2026-11-18 log), the agents disconnect,
# and the servers stayed up on 11-16, 17 and 18 (ticket learning log L-15). This script needs no NAT.
# ASCII only: Windows PowerShell 5.1 reads BOM-less files as ANSI.
param(
    [Parameter(Mandatory = $true)][string]$Region,
    [Parameter(Mandatory = $true)][string]$Cluster,
    [Parameter(Mandatory = $true)][string]$Services,
    [Parameter(Mandatory = $true)][string]$Asgs,
    [string]$Hook = "ecs-managed-draining-termination-hook",
    [int]$TimeoutSeconds = 600
)
$ErrorActionPreference = "Stop"
function Invoke-Aws([string[]]$Arguments) {
    $out = & aws @Arguments --region $Region --output text
    if ($LASTEXITCODE -ne 0) { throw "aws $($Arguments -join ' ') failed ($LASTEXITCODE)" }
    $out
}
function Get-Instances([string]$asg, [string]$filter) {
    @((Invoke-Aws @("autoscaling", "describe-auto-scaling-groups", "--auto-scaling-group-names", $asg,
        "--query", "AutoScalingGroups[0].Instances[$filter].InstanceId")) -split '\s+' | Where-Object { $_ -and $_ -ne "None" })
}

foreach ($service in @($Services -split ',' | Where-Object { $_ })) {
    $status = Invoke-Aws @("ecs", "describe-services", "--cluster", $Cluster, "--services", $service, "--query", "services[0].status")
    if ($status -eq "ACTIVE") { $null = Invoke-Aws @("ecs", "update-service", "--cluster", $Cluster, "--service", $service, "--desired-count", "0", "--query", "service.serviceName") }
}

$asgList = @($Asgs -split ',' | Where-Object { $_ })
foreach ($asg in $asgList) {
    $ids = Get-Instances $asg ""
    if ($ids.Count -gt 0) {
        $null = Invoke-Aws (@("autoscaling", "set-instance-protection", "--auto-scaling-group-name", $asg, "--no-protected-from-scale-in", "--instance-ids") + $ids)
    }
    $null = Invoke-Aws @("autoscaling", "update-auto-scaling-group", "--auto-scaling-group-name", $asg, "--desired-capacity", "0")
    "$(Get-Date -Format HH:mm:ss) $asg desired 0, $($ids.Count) instance(s) leaving"
}

$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
while ($true) {
    $left = 0
    foreach ($asg in $asgList) {
        # Right after an on apply, ECS may still be launching servers. They start protected from scale-in,
        # so desired 0 never removes them (2026-11-19 off apply timed out with 4 such servers). Release
        # protection and push desired back to 0 on every pass, not only at the start.
        $protected = Get-Instances $asg "?ProtectedFromScaleIn"
        if ($protected.Count -gt 0) {
            $null = Invoke-Aws (@("autoscaling", "set-instance-protection", "--auto-scaling-group-name", $asg, "--no-protected-from-scale-in", "--instance-ids") + $protected)
            "$(Get-Date -Format HH:mm:ss) $asg released scale-in protection on $($protected.Count) instance(s)"
        }
        $desired = Invoke-Aws @("autoscaling", "describe-auto-scaling-groups", "--auto-scaling-group-names", $asg, "--query", "AutoScalingGroups[0].DesiredCapacity")
        if ($desired -ne "0") {
            $null = Invoke-Aws @("autoscaling", "update-auto-scaling-group", "--auto-scaling-group-name", $asg, "--desired-capacity", "0")
            "$(Get-Date -Format HH:mm:ss) $asg desired $desired -> 0"
        }
        foreach ($id in (Get-Instances $asg "?LifecycleState=='Terminating:Wait'")) {
            # ECS may finish the same hook first; a second CONTINUE then fails and is fine to ignore.
            # PowerShell 5.1 turns native stderr into a terminating error under "Stop" even with 2>$null
            # (2026-11-19 off apply failed here), so this one call runs in a child scope with "Continue".
            & {
                $ErrorActionPreference = "Continue"
                & aws autoscaling complete-lifecycle-action --region $Region --auto-scaling-group-name $asg --lifecycle-hook-name $Hook `
                    --instance-id $id --lifecycle-action-result CONTINUE 2>$null
            }
            "$(Get-Date -Format HH:mm:ss) $id hook CONTINUE (exit $LASTEXITCODE)"
        }
        $left += (Get-Instances $asg "").Count
    }
    if ($left -eq 0) { break }
    if ((Get-Date) -gt $deadline) { throw "timed out after ${TimeoutSeconds}s: $left instance(s) still in the auto scaling groups" }
    Start-Sleep -Seconds 10
}
"$(Get-Date -Format HH:mm:ss) auto scaling groups empty"
