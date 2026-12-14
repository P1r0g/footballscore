#requires -Version 7.0
param(
    [string]$EnvFile = '.env',
    [long]$ExistingMatchId = 0
)
$ErrorActionPreference = 'Stop'
$config = Get-Content -LiteralPath $EnvFile -Raw | ConvertFrom-StringData

function Get-LocalUrl($name, $defaultPort) {
    $port = $config[$name]
    if (-not $port) { $port = $defaultPort }
    "http://localhost:$port"
}

function Open-DemoSession($userName, $password) {
    $credential = [pscredential]::new($userName, [Net.NetworkCredential]::new('', $password).SecurePassword)
    & "$PSScriptRoot/open-football-session.ps1" -Credential $credential -GatewayUrl $gateway -KeycloakUrl $keycloak
}

$gateway = Get-LocalUrl GATEWAY_PORT 28088
$keycloak = Get-LocalUrl KEYCLOAK_PORT 28085
$rest = Get-LocalUrl REST_PORT 28080
$prometheus = Get-LocalUrl PROMETHEUS_PORT 29090
$grafana = Get-LocalUrl GRAFANA_PORT 23000
$loki = Get-LocalUrl LOKI_PORT 23100
$tempo = Get-LocalUrl TEMPO_PORT 23200

$issuer = (Invoke-RestMethod "$keycloak/realms/footballscore/.well-known/openid-configuration").issuer
if ($issuer -ne "$keycloak/realms/footballscore") { throw "Неверный issuer: $issuer" }
$editor = Open-DemoSession 'demo-editor' $config.DEMO_EDITOR_PASSWORD

if ($ExistingMatchId) {
    $match = Invoke-RestMethod -WebSession $editor "$gateway/api/matches/$ExistingMatchId"
    if ($match.id -ne $ExistingMatchId -or $match.homeScore -lt 1) {
        throw 'В PostgreSQL ожидался ранее проверенный матч с голом.'
    }
    "PostgreSQL: матч $ExistingMatchId сохранился после пересоздания."
    return
}

$reader = Open-DemoSession 'demo-reader' $config.DEMO_READER_PASSWORD
$null = Invoke-RestMethod -WebSession $reader "$gateway/api/teams?page=0&size=20"
$forbidden = Invoke-WebRequest -WebSession $reader "$gateway/api/audit" -SkipHttpErrorCheck
$anonymous = Invoke-WebRequest "$rest/api/audit" -SkipHttpErrorCheck
if ($forbidden.StatusCode -ne 403 -or $anonymous.StatusCode -ne 401) {
    throw 'Ожидались ответы 403 для reader и 401 без токена.'
}

$socketUrl = (Get-LocalUrl NOTIFICATION_PORT 28084).Replace('http://', 'ws://')
$socket = [Net.WebSockets.ClientWebSocket]::new()
$deadline = [Threading.CancellationTokenSource]::new([timespan]::FromSeconds(60))
try {
    $null = $socket.ConnectAsync([uri]"$socketUrl/ws/notifications", $deadline.Token).GetAwaiter().GetResult()
    $match = & "$PSScriptRoot/new-demo-match.ps1" -Session $editor -GatewayUrl $gateway -IdempotencyKey ([guid]::NewGuid())
    $csrf = Invoke-RestMethod -WebSession $editor "$gateway/bff/csrf"
    $headers = @{$csrf.headerName = $csrf.token}
    $matchUrl = "$gateway/api/matches/$($match.id)"
    $null = Invoke-RestMethod -WebSession $editor -Method Patch "$matchUrl/status" -Headers $headers `
        -ContentType 'application/json' -Body '{"status":"LIVE"}'
    $goal = Invoke-RestMethod -WebSession $editor -Method Patch "$matchUrl/goal" -Headers $headers `
        -ContentType 'application/json' -Body (@{teamId = $match.homeTeam.id} | ConvertTo-Json)
    if ($goal.homeScore -ne 1) { throw 'REST не сохранил гол.' }

    $buffer = [ArraySegment[byte]]::new([byte[]]::new(8192))
    do {
        $message = [IO.MemoryStream]::new()
        try {
            do {
                $part = $socket.ReceiveAsync($buffer, $deadline.Token).GetAwaiter().GetResult()
                if ($part.MessageType -eq [Net.WebSockets.WebSocketMessageType]::Close) { throw 'WebSocket закрыт.' }
                $message.Write($buffer.Array, 0, $part.Count)
            } until ($part.EndOfMessage)
            $event = [Text.Encoding]::UTF8.GetString($message.ToArray()) | ConvertFrom-Json
        } finally {
            $message.Dispose()
        }
    } until ($event.eventType -eq 'match.enriched')
    "REST/PostgreSQL/RabbitMQ/gRPC/WebSocket: матч $($match.id), счёт $($goal.homeScore):$($goal.awayScore), получено match.enriched."
} finally {
    $deadline.Dispose()
    $socket.Dispose()
}

$trace = & "$PSScriptRoot/verify-audit-tracing.ps1" -Session $editor -GatewayUrl $gateway -TempoUrl $tempo
"OpenTelemetry/Tempo: $($trace.HttpSpans) HTTP spans, traceId=$($trace.TraceId)."

$grafanaAuth = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("admin:$($config.GRAFANA_ADMIN_PASSWORD)"))
$grafanaHeaders = @{Authorization = "Basic $grafanaAuth"}
foreach ($uid in 'prometheus', 'loki', 'tempo') {
    $null = Invoke-RestMethod "$grafana/api/datasources/uid/$uid" -Headers $grafanaHeaders
}
foreach ($uid in 'footballscore-observability', 'footballscore-audit-resilience') {
    $null = Invoke-RestMethod "$grafana/api/dashboards/uid/$uid" -Headers $grafanaHeaders
}
$jobs = (Invoke-RestMethod "$prometheus/api/v1/query?query=up").data.result
if (@($jobs | Where-Object { $_.value[1] -eq '1' }).Count -ne 6) { throw 'Ожидались шесть целей UP.' }

$metric = [uri]::EscapeDataString('sum by (job) (http_server_requests_seconds_count{job=~"demo-rest|audit-service",uri="/api/audit",status="200"})')
$logQuery = [uri]::EscapeDataString('{job="footballscore-apps"} |= "' + $trace.RequestId + '"')
foreach ($attempt in 1..12) {
    $series = (Invoke-RestMethod "$grafana/api/datasources/proxy/uid/prometheus/api/v1/query?query=$metric" -Headers $grafanaHeaders).data.result
    $logStreams = (Invoke-RestMethod "$loki/loki/api/v1/query_range?query=$logQuery&limit=20").data.result
    if (@($series | Where-Object { [double]$_.value[1] -gt 0 }).Count -eq 2 -and $logStreams.Count -gt 0) { break }
    Start-Sleep -Seconds 5
}
if (@($series | Where-Object { [double]$_.value[1] -gt 0 }).Count -ne 2) { throw 'Grafana не получила счётчики успешных запросов аудита.' }
if ($logStreams.Count -eq 0) { throw 'Loki не нашёл запрос аудита по Request ID.' }
"Prometheus/Grafana: шесть целей UP, два дашборда и счётчики HTTP 200 по audit-service и demo-rest."
"Alloy/Loki: найден запрос $($trace.RequestId) в $($logStreams.Count) потоках."
