param(
    [Parameter(Mandatory)][ValidateSet('Config','Up','Down','Status','Logs')][string]$Action,
    [Parameter(Mandatory)][ValidateSet('Fresh','Existing')][string]$Mode,
    # Optional verified standalone docker-compose executable; default uses docker compose.
    [string]$ComposeExecutable
)
$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot ('.env.' + $Mode.ToLowerInvariant())
if (-not (Test-Path -LiteralPath $envFile)) { throw 'Run New-Deployment.ps1 for the selected mode first.' }
if ($ComposeExecutable) { $exe = (Get-Command $ComposeExecutable -ErrorAction Stop).Source; $prefix = @() }
else { $exe = (Get-Command docker -ErrorAction Stop).Source; $prefix = @('compose') }
$arguments = $prefix + @('--project-name', ('fragpicker-' + $Mode.ToLowerInvariant()), '--project-directory', $PSScriptRoot,
    '--env-file', $envFile, '-f', (Join-Path $PSScriptRoot 'compose.yaml'))
if ($Mode -eq 'Fresh') { $arguments += @('-f', (Join-Path $PSScriptRoot 'compose.fresh.yaml')) }
# --quiet avoids dumping interpolated passwords. Up also validates before modifying containers.
& $exe @arguments config --quiet
if ($LASTEXITCODE -ne 0) { throw "Deployment config failed (exit $LASTEXITCODE)." }
$rendered = & $exe @arguments config --format json
if ($LASTEXITCODE -ne 0) { throw 'Deployment model could not be inspected.' }
try { $model = ($rendered -join "`n") | ConvertFrom-Json } catch { throw 'Deployment model is not valid JSON.' }
if ($Mode -eq 'Fresh' -and $model.services.api.environment.DB_URL -ne 'jdbc:mysql://db:3306/fragpicker?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true') {
    throw 'Fresh mode requires its isolated db service; an inherited or edited DB_URL was rejected.'
}
if ($Mode -eq 'Existing' -and -not $model.services.api.environment.DB_URL.StartsWith('jdbc:mysql://')) {
    throw 'Existing mode requires an explicit jdbc:mysql DB_URL.'
}
# Drop the expanded model instead of printing its credentials.
$rendered = $null; $model = $null
switch ($Action) {
    'Config' { Write-Output 'COMPOSE_CONFIG_OK runtime=NOT_TESTED'; return }
    'Up' { & $exe @arguments up --detach --build --wait --wait-timeout 600 }
    'Down' { & $exe @arguments down --timeout 60 } # Never -v / --volumes / database deletion.
    'Status' { & $exe @arguments ps --all }
    'Logs' { & $exe @arguments logs --tail 100 }
}
if ($LASTEXITCODE -ne 0) { throw "Compose $Action failed (exit $LASTEXITCODE)." }
Write-Output "COMPOSE_COMMAND_OK action=$Action mode=$Mode"
