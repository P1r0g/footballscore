function Get-AuditProtectionState {
    $text = (Invoke-WebRequest http://localhost:19080/actuator/prometheus).Content
    foreach ($state in @('closed','open','half_open')) {
        if ($text -match ('(?m)^footballscore_audit_breaker_state\{[^}]*state="'+$state+'"[^}]*\}\s+1(?:\.0)?\s*$')) {
            return $state
        }
    }
    throw 'Нет состояния breaker в метриках. Проверьте снимок и запуск demo-rest.'
}
function Get-AuditAttempts([string]$RequestId) {
    $file = Join-Path (Split-Path $PSScriptRoot -Parent) 'runtime-logs/demo-rest.log'
    @(Get-Content -LiteralPath $file | ForEach-Object { $_ | ConvertFrom-Json } |
        Where-Object { $_.requestId -eq $RequestId -and $_.event -eq 'audit.attempt' }).Count
}
