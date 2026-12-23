param([string]$LauncherPath = (Join-Path $PSScriptRoot 'Start-Server.ps1'))

# Synthetic configuration only: -Check never connects to MySQL or cloud services.
$ErrorActionPreference = 'Stop'
$launcher = (Resolve-Path -LiteralPath $LauncherPath).Path
$workspace = Split-Path (Split-Path $PSScriptRoot)
$testRoot = Join-Path $workspace ('.tools/startup-config-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testRoot -Force | Out-Null
$flags = @('AI_CHAT_ENABLED','PARSEVIDEO_ENABLED','OSS_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED',
    'MEDIA_WORKER_ENABLED','TRANSCRIPTION_WORKER_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED','KNOWLEDGE_INDEX_ENABLED',
    'DIGEST_WORKER_ENABLED','DIGEST_SCHEDULE_ENABLED','MEDIA_CLEANUP_ENABLED')
$base = @{
    DB_URL = 'jdbc:mysql://localhost:1/fixture'
    DB_USERNAME = 'fixture'
    DB_PASSWORD = 'fixture-only-password'
    JWT_SIGNING_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    AI_CHAT_API_KEY = 'fixture-only-ai-key'
    AI_CHAT_MODEL = 'fixture-model'
    PARSEVIDEO_BASE_URL = 'http://127.0.0.1:1/'
    OSS_BUCKET = 'fixture-only-bucket'
    OSS_ENDPOINT = 'oss-cn-shenzhen.aliyuncs.com'
    ALIBABA_CLOUD_ACCESS_KEY_ID = 'fixture-only-id'
    ALIBABA_CLOUD_ACCESS_KEY_SECRET = 'fixture-only-secret'
    TINGWU_APP_KEY = 'fixture-only-app'
}
foreach ($name in $flags) { $base[$name] = 'true' }
$tuning = @{
    TRANSCRIPTION_POLL_DELAY = '2s'
    TRANSCRIPTION_QUERY_DELAY = '1m'
    TRANSCRIPTION_LEASE_DURATION = '5m'
    TRANSCRIPTION_MAX_TASK_AGE = '24h'
    TRANSCRIPTION_MAX_FAILURES = '8'
    TRANSCRIPTION_RETRY_BASE_DELAY = '10s'
}
$configNames = @()
foreach ($file in @('application.yml','application-database.yml')) {
    $yaml = [IO.File]::ReadAllText((Join-Path (Split-Path $PSScriptRoot) "src/main/resources/$file"))
    $configNames += @([regex]::Matches($yaml, '\$\{([A-Z][A-Z0-9_]*)') | ForEach-Object { $_.Groups[1].Value })
}
$names = @($configNames + @($base.Keys) + @($tuning.Keys) + @('INDEX_RUNTIME_DIRECTORY') | Sort-Object -Unique)
$saved = @{}
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
    Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
}

function Write-Fixture([hashtable]$Values) {
    $path = Join-Path $testRoot ([guid]::NewGuid().ToString('N') + '.env')
    $lines = @($Values.Keys | Sort-Object | ForEach-Object { "$_=$($Values[$_])" })
    [IO.File]::WriteAllLines($path, $lines, [Text.UTF8Encoding]::new($false))
    return $path
}
function Check-Configuration([string]$Path) {
    $output = @(& $launcher -EnvFile $Path -Check)
    if ($output.Count -ne 1 -or $output[0] -ne 'Application configuration validated; database/cloud connectivity was not checked.') {
        throw 'Unexpected configuration-check output'
    }
}
function Expect-Rejection([string]$Path, [string]$Expected) {
    $caught = $null
    try { Check-Configuration $Path } catch { $caught = $_.Exception.Message }
    if ($caught -ne $Expected) { throw "Expected rejection was not observed: $Expected" }
    if ($caught -match 'fixture-only') { throw 'A rejection exposed a fixture credential' }
}
function Assert-EnvironmentRestored {
    foreach ($name in $names) {
        if (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name))) {
            throw "Configuration loading did not restore the environment: $name"
        }
    }
}

try {
    Check-Configuration (Write-Fixture $base)
    Assert-EnvironmentRestored
    Write-Output 'PASS full enabled configuration, including transcription worker'

    $values = $base.Clone()
    foreach ($name in $tuning.Keys) { $values[$name] = $tuning[$name] }
    Check-Configuration (Write-Fixture $values)
    Assert-EnvironmentRestored
    Write-Output 'PASS all transcription tuning variables'

    $values = @{}
    foreach ($name in @('DB_URL','DB_USERNAME','DB_PASSWORD','JWT_SIGNING_KEY')) { $values[$name] = $base[$name] }
    foreach ($name in $flags) { $values[$name] = 'false' }
    Check-Configuration (Write-Fixture $values)
    Assert-EnvironmentRestored
    Write-Output 'PASS local mode with external services disabled'

    $values = $base.Clone()
    $values['DB_URL'] = 'invalid-file-url'
    $env:DB_URL = $base['DB_URL']
    try {
        Check-Configuration (Write-Fixture $values)
        if ($env:DB_URL -ne $base['DB_URL']) { throw 'Existing process environment was not preserved' }
    } finally { $env:DB_URL = $null }
    Assert-EnvironmentRestored
    Write-Output 'PASS existing process environment takes precedence'

    $values = $base.Clone(); $values['AI_CHAT_API_KEY'] = ''
    Expect-Rejection (Write-Fixture $values) 'Missing environment variable: AI_CHAT_API_KEY'
    Assert-EnvironmentRestored
    Write-Output 'PASS missing enabled-service credential rejected without disclosure'

    $values = $base.Clone(); $values['TINGWU_ENABLED'] = 'false'
    Expect-Rejection (Write-Fixture $values) 'TRANSCRIPTION_WORKER_ENABLED requires TINGWU_ENABLED=true'
    Assert-EnvironmentRestored
    Write-Output 'PASS transcription dependency remains enforced'

    $values = $base.Clone(); $values['JWT_SIGNING_KEY'] = [Convert]::ToBase64String([byte[]]::new(16))
    Expect-Rejection (Write-Fixture $values) 'JWT_SIGNING_KEY requires at least 32 random bytes'
    Assert-EnvironmentRestored
    Write-Output 'PASS short JWT key rejected'

    $duplicate = Write-Fixture $base
    [IO.File]::AppendAllText($duplicate, "AI_CHAT_API_KEY=fixture-only-duplicate`n", [Text.UTF8Encoding]::new($false))
    Expect-Rejection $duplicate 'Duplicate environment variable: AI_CHAT_API_KEY'
    Assert-EnvironmentRestored
    Write-Output 'PASS duplicate assignments rejected'

    $values = $base.Clone(); $values['PATH'] = 'fixture-only-forbidden'
    Expect-Rejection (Write-Fixture $values) 'Unsupported application variable: PATH'
    Assert-EnvironmentRestored
    Write-Output 'PASS non-application variables remain forbidden'

    # Use the repository template itself, not a frozen list of the original twelve switches.
    $values = @{}
    foreach ($line in [IO.File]::ReadAllLines((Join-Path (Split-Path $PSScriptRoot) '.env.example'))) {
        if ($line -match '^([A-Z][A-Z0-9_]*)=(.*)$') { $values[$Matches[1]] = $Matches[2] }
    }
    foreach ($name in $base.Keys) { $values[$name] = $base[$name] }
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS current repository env template with synthetic required credentials'

    $local = @{}
    foreach ($name in @('DB_URL','DB_USERNAME','DB_PASSWORD','JWT_SIGNING_KEY')) { $local[$name] = $base[$name] }
    foreach ($name in $flags) { $local[$name] = 'false' }
    $optional = @('VISUAL_CLIENT_ENABLED','VISUAL_WORKER_ENABLED','VISUAL_SEMANTIC_ENABLED','CONCEPTS_EXTRACT_WITH_ENRICHMENT',
        'CLAIMS_EXTRACT_WITH_ENRICHMENT','CLAIMS_COMPARE_WITH_ENRICHMENT','CLAIMS_MANUAL_COMPARE_ENABLED','REVIEW_GENERATION_ENABLED','FEYNMAN_GENERATION_ENABLED','ACTION_AI_ENABLED')
    $values = $local.Clone(); foreach ($name in $optional) { $values[$name] = 'false' }
    $values['VISUAL_INDEX_REFRESH_ENABLED'] = 'true'; $values['VISUAL_OCR_ENABLED'] = 'true'; $values['CONCEPTS_ON_FIRST_INDEX'] = 'true'
    $values['AI_USAGE_CURRENCY'] = 'CNY'; $values['AI_USAGE_INPUT_PER_MILLION'] = ''; $values['AI_USAGE_OUTPUT_PER_MILLION'] = ''
    $values['IMAGE_SEARCH_MIN_SIMILARITY'] = '0.30'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS local optional modules and unpriced usage do not enable paid services'

    $values = $local.Clone(); $values['VISUAL_CLIENT_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'Missing environment variable: MEDIA_WORKER_TOKEN'; Assert-EnvironmentRestored
    Write-Output 'PASS enabled visual client requires internal token without logging it'

    $values = $local.Clone(); $values['VISUAL_WORKER_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'VISUAL_WORKER_ENABLED requires VISUAL_CLIENT_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS visual worker requires explicitly enabled client'

    $values = $local.Clone(); $values['VISUAL_WORKER_ENABLED'] = 'true'; $values['VISUAL_CLIENT_ENABLED'] = 'true'; $values['MEDIA_WORKER_TOKEN'] = 'fixture-only-media-token'
    Expect-Rejection (Write-Fixture $values) 'VISUAL_WORKER_ENABLED requires OSS_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS visual worker cannot run with private storage disabled'

    $values = $local.Clone(); $values['VISUAL_CLIENT_ENABLED'] = 'true'; $values['MEDIA_WORKER_TOKEN'] = 'fixture-only-media-token'; $values['VISUAL_CLIENT_ENDPOINT'] = 'http://127.0.0.1:8091'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS local visual client can be configured without starting cloud workers'

    $values = $local.Clone(); $values['CLAIMS_COMPARE_WITH_ENRICHMENT'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'CLAIMS_COMPARE_WITH_ENRICHMENT requires CLAIMS_EXTRACT_WITH_ENRICHMENT=true'; Assert-EnvironmentRestored
    Write-Output 'PASS automatic comparison requires explicit claim extraction'

    $values = $local.Clone(); $values['CLAIMS_MANUAL_COMPARE_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'CLAIMS_MANUAL_COMPARE_ENABLED requires AI_CHAT_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS manual comparison does not implicitly enable a model'

    $values = $local.Clone(); $values['CLAIMS_MANUAL_COMPARE_ENABLED'] = 'yes'
    Expect-Rejection (Write-Fixture $values) 'Expected true or false: CLAIMS_MANUAL_COMPARE_ENABLED'; Assert-EnvironmentRestored
    Write-Output 'PASS invalid optional boolean rejected'

    $values = $local.Clone(); $values['VISUAL_CLIENT_ENABLED'] = 'true'
    $env:VISUAL_CLIENT_ENABLED = 'false'
    try { Check-Configuration (Write-Fixture $values); if ($env:VISUAL_CLIENT_ENABLED -ne 'false') { throw 'Optional process override lost' } }
    finally { $env:VISUAL_CLIENT_ENABLED = $null }
    Assert-EnvironmentRestored
    Write-Output 'PASS process override wins for optional services'

    $values = $base.Clone(); $values['CLAIMS_EXTRACT_WITH_ENRICHMENT'] = 'true'; $values['CLAIMS_COMPARE_WITH_ENRICHMENT'] = 'true'; $values['CLAIMS_MANUAL_COMPARE_ENABLED'] = 'true'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS explicitly enabled comparison configuration with existing model'

    $values = $local.Clone(); $values['REVIEW_GENERATION_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'REVIEW_GENERATION_ENABLED requires AI_CHAT_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS review generation requires explicitly enabled chat provider'
    $values = $base.Clone(); $values['REVIEW_GENERATION_ENABLED'] = 'true'; $values['REVIEW_GENERATION_POLL_DELAY'] = '10s'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS explicit review generation environment variables accepted'
    $values = $local.Clone(); $values['REVIEW_GENERATION_ENABLED'] = 'yes'
    Expect-Rejection (Write-Fixture $values) 'Expected true or false: REVIEW_GENERATION_ENABLED'; Assert-EnvironmentRestored
    Write-Output 'PASS review generation invalid boolean rejected'
    $values = $local.Clone(); $values['FEYNMAN_GENERATION_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'FEYNMAN_GENERATION_ENABLED requires AI_CHAT_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS Feynman generation requires explicitly enabled chat provider'
    $values = $base.Clone(); $values['FEYNMAN_GENERATION_ENABLED'] = 'true'; $values['FEYNMAN_GENERATION_POLL_DELAY'] = '10s'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS explicit Feynman generation environment variables accepted'
    $values = $local.Clone(); $values['FEYNMAN_GENERATION_ENABLED'] = 'yes'
    Expect-Rejection (Write-Fixture $values) 'Expected true or false: FEYNMAN_GENERATION_ENABLED'; Assert-EnvironmentRestored
    Write-Output 'PASS Feynman generation invalid boolean rejected'
    $values = $local.Clone(); $values['ACTION_AI_ENABLED'] = 'true'
    Expect-Rejection (Write-Fixture $values) 'ACTION_AI_ENABLED requires AI_CHAT_ENABLED=true'; Assert-EnvironmentRestored
    Write-Output 'PASS action generation requires explicitly enabled chat provider'
    $values = $base.Clone(); $values['ACTION_AI_ENABLED'] = 'true'; $values['ACTION_AI_POLL_DELAY'] = '10s'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS explicit action generation environment variables accepted'
    $values = $local.Clone(); $values['ACTION_AI_ENABLED'] = 'yes'
    Expect-Rejection (Write-Fixture $values) 'Expected true or false: ACTION_AI_ENABLED'; Assert-EnvironmentRestored
    Write-Output 'PASS action generation invalid boolean rejected'
    $values = $local.Clone(); $values['REPORT_WORKER_ENABLED'] = 'true'; $values['REPORT_POLL_DELAY'] = '30s'; $values['REPORT_BATCH_SIZE'] = '1'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS facts-only periodic reports need no chat provider'
    $values = $local.Clone(); $values['REPORT_WORKER_ENABLED'] = 'false'
    Check-Configuration (Write-Fixture $values); Assert-EnvironmentRestored
    Write-Output 'PASS periodic reports can be explicitly disabled'
    $values = $local.Clone(); $values['REPORT_WORKER_ENABLED'] = 'yes'
    Expect-Rejection (Write-Fixture $values) 'Expected true or false: REPORT_WORKER_ENABLED'; Assert-EnvironmentRestored
    Write-Output 'PASS periodic report invalid boolean rejected'
    Write-Output '32 startup configuration checks passed; no database/cloud connectivity attempted.'
} finally {
    foreach ($name in $saved.Keys) {
        if ($null -eq $saved[$name]) { Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue }
        else { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }
}
