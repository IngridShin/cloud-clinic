# Starts the local-only course demo using Docker Desktop; does not install software.
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw 'Docker Desktop not found. Follow docs/WINDOWS.md (manual mode).' }
docker compose version
if ($LASTEXITCODE -ne 0) { throw 'Docker Compose is unavailable.' }
if (-not (Test-Path -LiteralPath '.env')) {
    $demo = [Guid]::NewGuid().ToString('N')
    @("CLINIC_DB_PASSWORD=$([Guid]::NewGuid().ToString('N'))", "CLINIC_ROOT_PASSWORD=$([Guid]::NewGuid().ToString('N'))", "CLINIC_DEMO_PASSWORD=$demo", "CLINIC_WEB_PORT=8088") | Set-Content -Encoding ascii .env
    Write-Host "Local demo login password: $demo"
} else { Write-Host 'Keeping your existing .env; the local demo login password is CLINIC_DEMO_PASSWORD in that file.' }
docker compose up --build -d
if ($LASTEXITCODE -ne 0) { throw 'Containers did not start. See: docker compose logs --tail 60 backend mysql' }
$port = 8088
$line = (Get-Content .env | Where-Object { $_ -match '^CLINIC_WEB_PORT=\d+$' } | Select-Object -First 1)
if ($line) { $port = [int]($line -split '=', 2)[1] }
$base = "http://localhost:$port"
for ($idx=0; $idx -lt 40; $idx++) {
    try {
        $r = Invoke-RestMethod -TimeoutSec 3 -Uri "$base/api/v1/departments"
        if ($r.code -eq 'OK') { Write-Host "Ready: $base  (demo01 / demo02 / staff)"; return }
    } catch { }
    Start-Sleep 2
}
Write-Host "Containers are starting; open $base after the backend is ready. See: docker compose logs --tail 60 backend"
