param([Parameter(Mandatory)][ValidateSet('Fresh','Existing')][string]$Mode)
$ErrorActionPreference = 'Stop'
$target = Join-Path $PSScriptRoot ('.env.' + $Mode.ToLowerInvariant())
if (Test-Path -LiteralPath $target) { throw 'Deployment config already exists; it was not overwritten.' }
function Secret {
    $bytes = New-Object byte[] 48
    [Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
    return [Convert]::ToBase64String($bytes)
}
$url = if ($Mode -eq 'Fresh') { 'jdbc:mysql://db:3306/fragpicker?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true' } else { '' }
$lines = @('API_BIND=127.0.0.1','API_PORT=6678',"DB_URL='$url'",'DB_USERNAME=fragpicker',
    ('DB_PASSWORD=' + (Secret)), ('MYSQL_ROOT_PASSWORD=' + (Secret)),
    ('JWT_SIGNING_KEY=' + (Secret)), ('MEDIA_WORKER_TOKEN=' + (Secret)), 'MODEL_DIRECTORY=./models')
# CreateNew refuses overwrite even if another process wins the race.
$stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
try { $bytes = [Text.UTF8Encoding]::new($false).GetBytes(($lines -join "`n") + "`n"); $stream.Write($bytes,0,$bytes.Length) } finally { $stream.Dispose() }
$application = Join-Path $PSScriptRoot '.env.application'
if (-not (Test-Path -LiteralPath $application)) { [IO.File]::Copy((Join-Path $PSScriptRoot 'application.env.example'), $application, $false) }
New-Item -ItemType Directory -Force (Join-Path $PSScriptRoot 'models') | Out-Null
Write-Output "DEPLOYMENT_CREATED mode=$Mode secrets=NOT_PRINTED"
if ($Mode -eq 'Existing') { Write-Output 'Set DB_URL, DB_USERNAME and DB_PASSWORD locally before validation; back up the existing database before starting Flyway.' }
