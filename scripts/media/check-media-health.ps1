param(
    [string]$BaseUrl = "http://127.0.0.1:8090",
    [int]$TimeoutSeconds = 600
)

$ErrorActionPreference = "Stop"
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
while ((Get-Date) -lt $deadline) {
    try {
        $live = Invoke-RestMethod -Method Get -Uri "$BaseUrl/health/live" -TimeoutSec 3
        try {
            $ready = Invoke-RestMethod -Method Get -Uri "$BaseUrl/health/ready" -TimeoutSec 3
            Write-Host "[OK] media processing live and ready"
            $ready | ConvertTo-Json -Depth 5
            exit 0
        } catch {
            $detail = $_.ErrorDetails.Message
            Write-Host "Waiting for models: $detail"
        }
    } catch {
        Write-Host "Waiting for media service at $BaseUrl"
    }
    Start-Sleep -Seconds 5
}
throw "Media processing did not become ready within $TimeoutSeconds seconds."
