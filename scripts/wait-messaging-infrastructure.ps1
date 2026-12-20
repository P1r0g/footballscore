#requires -Version 7.0
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/messaging-functions.ps1"
$deadline = [datetime]::UtcNow.AddSeconds(120)
do {
    $null = Invoke-FootballCompose exec -T postgres pg_isready -U football -d footballscore 2>$null
    $db = $LASTEXITCODE -eq 0
    $null = Invoke-FootballCompose exec -T audit-postgres pg_isready -U football_audit -d footballscore_audit 2>$null
    $audit = $LASTEXITCODE -eq 0
    $null = Invoke-FootballCompose exec -T rabbitmq rabbitmq-diagnostics -q ping 2>$null
    $rabbit = $LASTEXITCODE -eq 0
    $null = Invoke-FootballCompose exec -T redis redis-cli ping 2>$null
    $redis = $LASTEXITCODE -eq 0
    $issuer = $false
    try {
        $oidc = Invoke-RestMethod -TimeoutSec 3 'http://localhost:8085/realms/footballscore/.well-known/openid-configuration'
        $issuer = $oidc.issuer -eq 'http://localhost:8085/realms/footballscore'
    } catch {}
    if ($db -and $audit -and $rabbit -and $redis -and $issuer) {
        [pscustomobject]@{Status='OK';Postgres=$db;AuditPostgres=$audit;RabbitMQ=$rabbit;Redis=$redis;OidcIssuer=$oidc.issuer}
        return
    }
    Start-Sleep -Seconds 2
} while ([datetime]::UtcNow -lt $deadline)
throw "Инфраструктура не готова: postgres=$db audit=$audit rabbit=$rabbit redis=$redis oidc=$issuer"
