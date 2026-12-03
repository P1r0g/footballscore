#requires -Version 7.0
param(
    [Parameter(Mandatory)] [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [Microsoft.PowerShell.Commands.WebRequestSession]$ReaderSession,
    [string]$GatewayUrl = 'http://localhost:8088'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/audit-protection-functions.ps1"

function Read-Audit {
    & "$PSScriptRoot/invoke-audit.ps1" -GatewayUrl $GatewayUrl -Session $Session
}
function Wait-AuditReady {
    foreach ($i in 1..20) {
        $reply = Read-Audit
        if ($reply.StatusCode -eq 200 -and $null -ne $reply.Body.entries -and (Get-AuditProtectionState) -eq 'closed') { return }
        Start-Sleep -Seconds 1
    }
    throw 'Ожидался доступный журнал в NORMAL и состояние closed. Проверьте профиль, роль и Toxiproxy.'
}

try {
    $null = & "$PSScriptRoot/set-audit-diagnostic-mode.ps1" -Mode NORMAL
    Wait-AuditReady
    $null = & "$PSScriptRoot/set-audit-diagnostic-mode.ps1" -Mode FAIL -Seconds 90
    $failed = $null
    $blocked = $null
    foreach ($i in 1..12) {
        $reply = Read-Audit
        if ($reply.Reason -eq 'DEPENDENCY_UNAVAILABLE' -and $reply.StatusCode -eq 502) { $failed = $reply }
        elseif ($reply.Reason -eq 'CIRCUIT_OPEN' -and $reply.StatusCode -eq 503) { $blocked = $reply; break }
        else {
            $reply | Format-List StatusCode, Reason, RequestId, TraceId, Body | Out-Host

            Select-String -Path '.\runtime-logs\gateway-service.log',
                                '.\runtime-logs\demo-rest.log',
                                '.\runtime-logs\audit-service.log' `
                -SimpleMatch -Pattern $reply.RequestId, $reply.TraceId |
                Select-Object -Last 12 |
                ForEach-Object { "$($_.Filename): $($_.Line)" } |
                Out-Host

            throw "Неожиданный ответ в FAIL на запросе № $i"
        }
    }
    if (-not $failed -or -not $blocked) { throw 'Не удалось воспроизвести переход в OPEN.' }
    $failedAttempts = Get-AuditAttempts $failed.RequestId
    $blockedAttempts = Get-AuditAttempts $blocked.RequestId
    if ($failedAttempts -ne 2 -or $blockedAttempts -ne 0) { throw 'Ошибка при проверке числа сетевых попыток.' }
    $anonymous = Invoke-WebRequest 'http://localhost:8080/api/audit' -SkipHttpErrorCheck
    if ($anonymous.StatusCode -ne 401) { throw 'Без токена ожидался 401.' }
    $readerStatus = $null
    if ($ReaderSession) {
        $reader = & "$PSScriptRoot/invoke-audit.ps1" -Session $ReaderSession -GatewayUrl $GatewayUrl
        $readerStatus = $reader.StatusCode
        if ($readerStatus -ne 403 -or (Get-AuditAttempts $reader.RequestId) -ne 0) { throw 'Для reader ожидался 403 до вызова аудита.' }
    }
    $null = & "$PSScriptRoot/set-audit-diagnostic-mode.ps1" -Mode NORMAL
    Start-Sleep -Seconds 11
    $first = Read-Audit
    $firstState = Get-AuditProtectionState
    $second = Read-Audit
    if ($first.StatusCode -ne 200 -or $firstState -ne 'half_open' -or
        $second.StatusCode -ne 200 -or (Get-AuditProtectionState) -ne 'closed') {
        throw 'Ожидалось восстановление через HALF_OPEN.'
    }
    $null = & "$PSScriptRoot/set-audit-diagnostic-mode.ps1" -Mode SLOW -Seconds 30
    $burst = @(& "$PSScriptRoot/invoke-audit-burst.ps1" -GatewayUrl $GatewayUrl -Session $Session)
    $capacity = @($burst | Where-Object { $_.StatusCode -eq 503 -and $_.Reason -eq 'CAPACITY_LIMIT' }).Count
    if ($burst.Count -ne 20 -or $capacity -eq 0) { throw 'В залпе ожидался CAPACITY_LIMIT.' }
} finally {
    $null = & "$PSScriptRoot/set-audit-diagnostic-mode.ps1" -Mode NORMAL
}
Wait-AuditReady
[pscustomobject]@{
    Status='OK'; FailedAttempts=$failedAttempts; OpenAttempts=$blockedAttempts
    FirstProbeState=$firstState; FinalState=(Get-AuditProtectionState); CapacityRejected=$capacity
    TeamsStatus=200; AnonymousStatus=$anonymous.StatusCode; ReaderStatus=$readerStatus
    FailedTraceId=$failed.TraceId; BlockedTraceId=$blocked.TraceId
}
