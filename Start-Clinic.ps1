# Starts the local-only course demo using Docker Desktop; does not install software.
param([switch]$NoAI)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw 'Docker Desktop not found. Follow docs/WINDOWS.md (manual mode).' }
docker compose version
if ($LASTEXITCODE -ne 0) { throw 'Docker Compose is unavailable.' }
if (-not (Test-Path -LiteralPath '.env')) {
    $demo = [Guid]::NewGuid().ToString('N')
    @("CLINIC_DB_PASSWORD=$([Guid]::NewGuid().ToString('N'))", "CLINIC_ROOT_PASSWORD=$([Guid]::NewGuid().ToString('N'))", "CLINIC_DEMO_PASSWORD=$demo", "CLINIC_WEB_PORT=8092", "CLINIC_AI_THRESHOLD=0.90", "CLINIC_AI_TIMEOUT_MS=3000") | Set-Content -Encoding ascii .env
    Write-Host "Local demo login password: $demo"
} else { Write-Host 'Keeping your existing .env; the local demo login password is CLINIC_DEMO_PASSWORD in that file.' }
$priorAiEnabled = [Environment]::GetEnvironmentVariable('CLINIC_AI_ENABLED','Process')
try {
$env:CLINIC_AI_ENABLED = if ($NoAI) { 'false' } else { 'true' }
if ($NoAI) { docker compose up --build -d } else { docker compose --profile ai up --build -d }
if ($LASTEXITCODE -ne 0) { throw 'Containers did not start. See: docker compose logs --tail 60 backend mysql' }
if (-not $NoAI) {
    $model = 'qwen3:4b-instruct'
    $expected = '0edcdef34593eac1aa2be9c7d06c432dcf81945adca5eca2f27662c18f168ba0'
    $mf = "/root/.ollama/models/manifests/registry.ollama.ai/library/qwen3/4b-instruct"
    $ready = $false
    for ($n=0; $n -lt 30; $n++) {
        docker compose exec -T ollama ollama list *> $null
        if ($LASTEXITCODE -eq 0) { $ready=$true;break }; Start-Sleep 1
    }
    if (-not $ready) { throw 'Local Ollama did not start. Use .\Start-Clinic.ps1 -NoAI for manual-only mode.' }
    docker compose exec -T ollama sh -c "test -f $mf"
    if ($LASTEXITCODE -ne 0) {
        Write-Host 'First run: downloading the Qwen model (~2.5 GB). Keep this window open.'
        docker compose exec -T ollama ollama pull $model
        if ($LASTEXITCODE -ne 0) { throw 'Model download failed. Retry later or use -NoAI.' }
    }
    $hashline = docker compose exec -T ollama sha256sum $mf
    if ($LASTEXITCODE -ne 0 -or -not ($hashline -like "$expected *")) {
        $env:CLINIC_AI_ENABLED='false'
        docker compose up -d backend
        throw 'Model digest differs from the evaluated release. AI disabled. Keep manual selection or revalidate.'
    }
    Write-Host 'Warming the local model and active-rule prompt; first load may take a while.'
    docker compose exec -T backend java '-Dloader.main=clinic.triage.Prewarm' -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher
    if ($LASTEXITCODE -ne 0) { Write-Warning 'AI warm-up was not confirmed. Re-run the launcher before an AI demo; manual selection is still available.' }
}
$port = 8092
$line = (Get-Content .env | Where-Object { $_ -match '^CLINIC_WEB_PORT=\d+$' } | Select-Object -First 1)
if ($line) { $port = [int]($line -split '=', 2)[1] }
$base = "http://localhost:$port"
for ($idx=0; $idx -lt 40; $idx++) {
    try {
        $r = Invoke-RestMethod -TimeoutSec 3 -Uri "$base/api/v1/ready"
        if ($r.code -eq 'OK') { Write-Host "Ready: $base  (demo01 or outpatient workflow accounts; see docs/COMPLETE.md)"; return }
    } catch { }
    Start-Sleep 2
}
Write-Host "Containers are starting; open $base after the backend is ready. See: docker compose logs --tail 60 backend"
} finally {
    # Do not leave an override in the caller's PowerShell after configuring the containers.
    [Environment]::SetEnvironmentVariable('CLINIC_AI_ENABLED',$priorAiEnabled,'Process')
}
