param([string]$MySqlBin, [switch]$AndroidAuth, [int]$HttpPort = 0, [switch]$Gradle, [switch]$AndroidChatLive, [switch]$AndroidKnowledgeFixture, [switch]$AndroidDigestLive,
    [string]$AndroidGradleInitScript, [string]$AndroidTestClass, [switch]$AndroidRetryFixture, [switch]$AndroidPreviewFixture,
    [switch]$KeepTestData, [ValidateRange(256,1048576)][int]$MinimumFreeMB=2048,
    [ValidatePattern('^[A-Za-z0-9_.$*#?+,\-]+$')][string]$TestSelection, [switch]$Offline)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'MySqlFixtureLifecycle.ps1')
if ($Gradle -and $TestSelection) { throw 'TestSelection uses Maven patterns; omit Gradle or omit TestSelection' }
if ($AndroidChatLive -and (-not $AndroidAuth -or [string]::IsNullOrWhiteSpace($env:AI_CHAT_API_KEY))) {
    throw 'AndroidChatLive requires AndroidAuth and AI_CHAT_API_KEY in the process environment'
}
if ($AndroidKnowledgeFixture -and -not $AndroidAuth) { throw 'AndroidKnowledgeFixture requires AndroidAuth' }
if ($AndroidRetryFixture -and -not $AndroidAuth) { throw 'AndroidRetryFixture requires AndroidAuth' }
if ($AndroidPreviewFixture -and (-not $AndroidAuth -or $Gradle -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'AndroidPreviewFixture requires AndroidAuth, Maven test classes and disabled live cloud services'
}
if ($AndroidDigestLive -and (-not $AndroidChatLive -or -not $AndroidKnowledgeFixture)) { throw 'AndroidDigestLive requires AndroidChatLive and AndroidKnowledgeFixture' }
if ($AndroidTestClass -eq 'com.fragpicker.android.ComparisonJobsDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Comparison device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.ReviewGenerationDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Review generation device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.DailyRecapDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Daily recap device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.FeynmanDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Feynman device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.TopicDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Topic device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.PlanDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Learning-plan device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.ActionDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Practice-action device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.ActionAiDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Model action device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.ReportDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Report device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -eq 'com.fragpicker.android.ReportAnalysisDeviceIntegrationTest' -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Report analysis device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -in @('com.fragpicker.android.ExportApiDeviceIntegrationTest','com.fragpicker.android.ExportDeviceIntegrationTest') -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Export device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if ($AndroidTestClass -in @('com.fragpicker.android.OfflineReviewSyncApiDeviceIntegrationTest','com.fragpicker.android.OfflinePackageApiDeviceIntegrationTest','com.fragpicker.android.OfflineDownloadDeviceIntegrationTest','com.fragpicker.android.SyncIdentityApiDeviceIntegrationTest','com.fragpicker.android.OfflineReviewCycleDeviceTest') -and
    (-not $AndroidAuth -or -not $AndroidKnowledgeFixture -or $Gradle -or $AndroidPreviewFixture -or $AndroidChatLive -or $AndroidDigestLive)) {
    throw 'Offline review sync device verification requires AndroidAuth, AndroidKnowledgeFixture, Maven and disabled live providers'
}
if (-not $MySqlBin) {
    $MySqlBin = Split-Path (Get-Command mysqld.exe -ErrorAction Stop).Source
}
$serverRoot = Split-Path $PSScriptRoot
$workspaceRoot = Split-Path $serverRoot
$fixture = New-MySqlTestFixture -WorkspaceRoot $workspaceRoot -MinimumFreeMB $MinimumFreeMB
$testRoot = $fixture.Root
$dataPath = Join-Path $testRoot 'data'
$mysqlBase = Split-Path $MySqlBin
$mysqld = Join-Path $MySqlBin 'mysqld.exe'
$mysql = Join-Path $MySqlBin 'mysql.exe'
$mysqladmin = Join-Path $MySqlBin 'mysqladmin.exe'
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$listener.Start()
$port = $listener.LocalEndpoint.Port
$fixture.Port = $port
$listener.Stop()
$savedEnvironment = @{}
$testServiceFlags = @('AI_CHAT_ENABLED','PARSEVIDEO_ENABLED','OSS_ENABLED','TINGWU_ENABLED','INGESTION_WORKER_ENABLED',
    'MEDIA_WORKER_ENABLED','VISUAL_CLIENT_ENABLED','VISUAL_WORKER_ENABLED','VISUAL_EMBEDDING_WORKER_ENABLED','TRANSCRIPTION_WORKER_ENABLED','MEDIA_CLEANUP_ENABLED','KNOWLEDGE_ENRICHMENT_ENABLED',
    'KNOWLEDGE_INDEX_ENABLED','DIGEST_WORKER_ENABLED','DIGEST_SCHEDULE_ENABLED','CLAIMS_MANUAL_COMPARE_ENABLED','REVIEW_GENERATION_ENABLED','FEYNMAN_GENERATION_ENABLED','ACTION_AI_ENABLED','REPORT_WORKER_ENABLED','OFFLINE_WORKER_ENABLED')
foreach ($name in (@('DB_TEST_URL','DB_TEST_USERNAME','DB_TEST_PASSWORD','MYSQL_PWD','JWT_SIGNING_KEY',
        'DB_URL','DB_USERNAME','DB_PASSWORD','SERVER_PORT','ANDROID_DISCOVERY_FIXTURE','ANDROID_KNOWLEDGE_FIXTURE','ANDROID_GRAPH_FIXTURE','ANDROID_CLAIMS_FIXTURE','ANDROID_COMPARISON_FIXTURE','ANDROID_RETRY_FIXTURE','ANDROID_PREVIEW_FIXTURE','ANDROID_REVIEW_GENERATION_FIXTURE','ANDROID_FEYNMAN_FIXTURE','ANDROID_ACTION_FIXTURE','ANDROID_ACTION_AI_FIXTURE','ANDROID_REPORT_ANALYSIS_FIXTURE') + $testServiceFlags)) {
    $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name)
}
$testProcess = $null
$apiProcess = $null
$mysqlIdentityVerified = $false
try {
    $env:MYSQL_PWD = $null
    & $mysqld '--no-defaults' '--initialize-insecure' "--basedir=$mysqlBase" "--datadir=$dataPath" '--console' *> (Join-Path $testRoot 'initialize.log')
    if ($LASTEXITCODE -ne 0) { throw "Test MySQL initialization failed; see $testRoot/initialize.log" }
    $arguments = @('--no-defaults', "`"--basedir=$mysqlBase`"", "`"--datadir=$dataPath`"",
        '--bind-address=127.0.0.1', "--port=$port", '--mysqlx=0', '--skip-log-bin', '--console')
    $testProcess = Start-Process -FilePath $mysqld -ArgumentList $arguments -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $testRoot 'stdout.log') -RedirectStandardError (Join-Path $testRoot 'stderr.log')
    $ready = $false
    for ($attempt=0; $attempt -lt 80; $attempt++) {
        if ($testProcess.HasExited) { throw "Test MySQL exited; see $testRoot/stderr.log" }
        & $mysqladmin '--no-defaults' '--host=127.0.0.1' "--port=$port" '--user=root' 'ping' *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        if ($testProcess.HasExited) { throw "Test MySQL exited; see $testRoot/stderr.log" }
        Start-Sleep -Milliseconds 250
    }
    if (-not $ready) { throw 'Test MySQL did not become ready' }
    $identity = & $mysql '--no-defaults' '--host=127.0.0.1' "--port=$port" '--user=root' '--batch' '--raw' '--skip-column-names' '--execute=SELECT @@datadir, @@port;'
    if ($LASTEXITCODE -ne 0) { throw 'Could not read test database identity' }
    $parts = ([string]$identity).Trim() -split "`t"
    if ($parts.Count -ne 2) { throw 'Invalid test database identity response' }
    Assert-MySqlTestDatabaseIdentity -Fixture $fixture -ReportedDirectory $parts[0] -ReportedPort ([int]$parts[1])
    $mysqlIdentityVerified = $true
    $testPassword = [guid]::NewGuid().ToString('N')
    $setupSql = "CREATE DATABASE fragpicker_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; ALTER USER 'root'@'localhost' IDENTIFIED BY '$testPassword';"
    & $mysql '--no-defaults' '--host=127.0.0.1' "--port=$port" '--user=root' "--execute=$setupSql"
    if ($LASTEXITCODE -ne 0) { throw 'Could not configure isolated test database' }
    $env:MYSQL_PWD = $testPassword
    $env:DB_TEST_URL = "jdbc:mysql://127.0.0.1:$port/fragpicker_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&sslMode=DISABLED"
    $env:DB_TEST_USERNAME = 'root'
    $env:DB_TEST_PASSWORD = $testPassword
    $env:JWT_SIGNING_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    if ($AndroidTestClass -eq 'com.fragpicker.android.DiscoveryDeviceIntegrationTest') {
        if (-not $AndroidKnowledgeFixture) { throw 'DiscoveryDeviceIntegrationTest requires AndroidKnowledgeFixture' }
        $env:ANDROID_DISCOVERY_FIXTURE = '1'
    } else { $env:ANDROID_DISCOVERY_FIXTURE = '0' }
    if ($AndroidTestClass -eq 'com.fragpicker.android.GraphDeviceIntegrationTest' -and -not $AndroidKnowledgeFixture) {
        throw 'GraphDeviceIntegrationTest requires AndroidKnowledgeFixture'
    }
    $env:ANDROID_GRAPH_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.GraphDeviceIntegrationTest') { 'true' } else { 'false' }
    if ($AndroidTestClass -in @('com.fragpicker.android.ClaimsDeviceIntegrationTest','com.fragpicker.android.ComparisonJobsDeviceIntegrationTest') -and -not $AndroidKnowledgeFixture) { throw 'ClaimsDeviceIntegrationTest requires AndroidKnowledgeFixture' }
    $env:ANDROID_CLAIMS_FIXTURE = if ($AndroidTestClass -in @('com.fragpicker.android.ClaimsDeviceIntegrationTest','com.fragpicker.android.ComparisonJobsDeviceIntegrationTest')) { 'true' } else { 'false' }
    $env:ANDROID_REVIEW_GENERATION_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.ReviewGenerationDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_REPORT_ANALYSIS_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.ReportAnalysisDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_ACTION_AI_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.ActionAiDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_ACTION_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.ActionDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_FEYNMAN_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.FeynmanDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_COMPARISON_FIXTURE = if ($AndroidTestClass -eq 'com.fragpicker.android.ComparisonJobsDeviceIntegrationTest') { 'true' } else { 'false' }
    $env:ANDROID_KNOWLEDGE_FIXTURE = if ($AndroidKnowledgeFixture) { 'true' } else { 'false' }
    $env:ANDROID_RETRY_FIXTURE = if ($AndroidRetryFixture) { 'true' } else { 'false' }
    $env:ANDROID_PREVIEW_FIXTURE = if ($AndroidPreviewFixture) { 'true' } else { 'false' }
    # Isolated verification uses explicit overrides, including the packaged Android test backend.
    foreach ($name in $testServiceFlags) { [Environment]::SetEnvironmentVariable($name,'false') }
    Write-Output "Running integration tests on isolated MySQL at localhost:$port. Existing MySQL service is untouched."
    Assert-MySqlTestHeadroom -WorkspaceRoot $workspaceRoot -MinimumFreeMB $MinimumFreeMB
    if ($Gradle) {
        $buildArguments = @('-p',$serverRoot,'clean','build','--no-daemon','--console=plain')
        if ($Offline) { $buildArguments += '--offline' }
        & (Join-Path $serverRoot 'gradlew.bat') @buildArguments
    } else {
        $buildArguments = @('-B','-ntp','-f',(Join-Path $serverRoot 'pom.xml'))
        if ($Offline) { $buildArguments += '-o' }
        if ($TestSelection) { $buildArguments += "-Dtest=$TestSelection" }
        & (Join-Path $serverRoot 'mvnw.cmd') @buildArguments 'verify'
    }
    if ($LASTEXITCODE -ne 0) { throw 'MySQL integration verification failed' }
    if ($AndroidAuth) {
        Assert-MySqlTestHeadroom -WorkspaceRoot $workspaceRoot -MinimumFreeMB $MinimumFreeMB
        $httpListener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $HttpPort)
        $httpListener.Start()
        $HttpPort = $httpListener.LocalEndpoint.Port
        $httpListener.Stop()
        if ($HttpPort -lt 1024 -or $HttpPort -gt 65535) { throw 'HttpPort must be 1024 to 65535' }
        $env:DB_URL = $env:DB_TEST_URL
        $env:DB_USERNAME = $env:DB_TEST_USERNAME
        $env:DB_PASSWORD = $env:DB_TEST_PASSWORD
        $env:SERVER_PORT = "$HttpPort"
        $env:AI_CHAT_ENABLED = if ($AndroidChatLive) { 'true' } else { 'false' }
        $env:DIGEST_WORKER_ENABLED = if ($AndroidDigestLive) { 'true' } else { 'false' }
        $jarDirectory = if ($Gradle) { 'build/libs' } else { 'target' }
        $jar = Join-Path $serverRoot "$jarDirectory/fragpicker-server-0.1.0-SNAPSHOT.jar"
        $javaExe = Join-Path $env:JAVA_HOME 'bin/java.exe'
        $javaArguments = @('-jar', "`"$jar`"")
        if ($env:ANDROID_REPORT_ANALYSIS_FIXTURE -eq 'true') {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.ReportAnalysisDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        } elseif ($env:ANDROID_ACTION_AI_FIXTURE -eq 'true') {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.ActionAiDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        } elseif ($env:ANDROID_FEYNMAN_FIXTURE -eq 'true') {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.FeynmanDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        } elseif ($env:ANDROID_REVIEW_GENERATION_FIXTURE -eq 'true') {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.ReviewGenerationDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        } elseif ($env:ANDROID_COMPARISON_FIXTURE -eq 'true') {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.ComparisonDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        } elseif ($AndroidPreviewFixture) {
            $javaArguments = @("-Dloader.path=$serverRoot/target/test-classes",
                '-Dloader.main=com.fragpicker.PreviewDeviceBackend', '-cp', "`"$jar`"",
                'org.springframework.boot.loader.launch.PropertiesLauncher')
        }
        if ($AndroidTestClass -eq 'com.fragpicker.android.ReportDeviceIntegrationTest') {
            # Exercise the real free worker; no test-only endpoint or model/provider is enabled.
            $javaArguments += @('--fragpicker.reports.enabled=true','--fragpicker.reports.poll-delay=1s')
        }
        if ($AndroidTestClass -in @('com.fragpicker.android.ExportApiDeviceIntegrationTest','com.fragpicker.android.ExportDeviceIntegrationTest')) {
            # Real packaged free worker; no test-only provider or production endpoint is introduced.
            $javaArguments += @('--fragpicker.exports.enabled=true','--fragpicker.exports.poll-delay=1s')
        }
        if ($AndroidTestClass -in @('com.fragpicker.android.OfflinePackageApiDeviceIntegrationTest','com.fragpicker.android.OfflineDownloadDeviceIntegrationTest','com.fragpicker.android.SyncIdentityApiDeviceIntegrationTest','com.fragpicker.android.OfflineReviewCycleDeviceTest')) {
            # Exact-class real free package worker; no cloud provider or test write endpoint.
            $javaArguments += @('--fragpicker.offline-packages.enabled=true','--fragpicker.offline-packages.poll-delay=1s')
        }
        $apiProcess = Start-Process -FilePath $javaExe -ArgumentList ($javaArguments + @(
            '--spring.profiles.active=database', '--server.address=127.0.0.1')) -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $testRoot 'api-stdout.log') -RedirectStandardError (Join-Path $testRoot 'api-stderr.log')
        $healthy = $false
        for ($attempt=0; $attempt -lt 120; $attempt++) {
            if ($apiProcess.HasExited) { throw "Test backend exited; see $testRoot/api-stderr.log" }
            try {
                $health = Invoke-RestMethod -Uri "http://127.0.0.1:$HttpPort/actuator/health" -TimeoutSec 1
                if ($health.status -eq 'UP') { $healthy = $true; break }
            } catch { }
            Start-Sleep -Milliseconds 250
        }
        if (-not $healthy) { throw 'Isolated backend did not become healthy' }
        Write-Output 'Running Android login integration against the isolated real backend and database.'
        $androidArguments = @('-p', (Join-Path $workspaceRoot 'Android'),
            "-PAPI_BASE_URL=http://10.0.2.2:$HttpPort", '-Pandroid.testInstrumentationRunnerArguments.realBackend=true',
            ':app:assembleDebug', ':app:lintDebug', ':app:connectedDebugAndroidTest')
        if ($AndroidGradleInitScript) { $androidArguments += @('-I', (Resolve-Path -LiteralPath $AndroidGradleInitScript).Path) }
        if ($AndroidTestClass) { $androidArguments += "-Pandroid.testInstrumentationRunnerArguments.class=$AndroidTestClass" }
        if ($AndroidChatLive) { $androidArguments += '-Pandroid.testInstrumentationRunnerArguments.chatLive=true' }
        if ($AndroidKnowledgeFixture) { $androidArguments += '-Pandroid.testInstrumentationRunnerArguments.knowledgeFixture=true' }
        if ($AndroidPreviewFixture) { $androidArguments += '-Pandroid.testInstrumentationRunnerArguments.previewFixture=true' }
        if ($AndroidRetryFixture) { $androidArguments += '-Pandroid.testInstrumentationRunnerArguments.retryFixture=true' }
        if ($AndroidDigestLive) { $androidArguments += '-Pandroid.testInstrumentationRunnerArguments.digestLive=true' }
        if ($AndroidTestClass -eq 'com.fragpicker.android.OfflineReviewCycleDeviceTest') {
            # UTP uninstalls the app after a test task; build once and run three real processes instead.
            $androidArguments = @($androidArguments | Where-Object { $_ -ne ':app:connectedDebugAndroidTest' }) + ':app:assembleDebugAndroidTest'
        }
        & (Join-Path $workspaceRoot 'Android/gradlew.bat') @androidArguments
        if ($LASTEXITCODE -ne 0) { throw 'Android authentication verification failed' }
        if ($AndroidTestClass -eq 'com.fragpicker.android.OfflineReviewCycleDeviceTest') {
            & (Join-Path $workspaceRoot 'Android/scripts/Test-OfflineReviewCycle.ps1') -Serial $env:ANDROID_SERIAL -EvidenceDir (Join-Path $testRoot 'offline-review-cycle')
        }

        if ($env:ANDROID_REPORT_ANALYSIS_FIXTURE -eq 'true') {
            $calls = @(Select-String -LiteralPath (Join-Path $testRoot 'api-stdout.log') -Pattern '^REPORT_ANALYSIS_DEVICE_PROVIDER_CALL [0-9]+$')
            if ($calls.Count -ne 1) { throw 'Report analysis fixture expected exactly one local provider request' }
            Write-Output 'Verified exactly one local report analysis provider request; no external cloud provider contacted.'
        }
        if ($env:ANDROID_REVIEW_GENERATION_FIXTURE -eq 'true') {
            $calls = @(Select-String -LiteralPath (Join-Path $testRoot 'api-stdout.log') -Pattern '^REVIEW_DEVICE_PROVIDER_CALL [0-9]+$')
            if ($calls.Count -ne 1) { throw 'Review fixture expected exactly one local provider request' }
            Write-Output 'Verified exactly one local review provider request; no external cloud provider contacted.'
        }
        if ($env:ANDROID_ACTION_AI_FIXTURE -eq 'true') {
            $calls = @(Select-String -LiteralPath (Join-Path $testRoot 'api-stdout.log') -Pattern '^ACTION_AI_DEVICE_PROVIDER_CALL [0-9]+$')
            if ($calls.Count -ne 1) { throw 'Model action fixture expected exactly one local provider request' }
            Write-Output 'Verified exactly one local model action provider request; no external cloud provider contacted.'
        }
        if ($env:ANDROID_FEYNMAN_FIXTURE -eq 'true') {
            $calls = @(Select-String -LiteralPath (Join-Path $testRoot 'api-stdout.log') -Pattern '^FEYNMAN_DEVICE_PROVIDER_CALL [0-9]+$')
            if ($calls.Count -ne 1) { throw 'Feynman fixture expected exactly one local provider request' }
            Write-Output 'Verified exactly one local Feynman provider request; no external cloud provider contacted.'
        }
    }
} finally {
    try {
        if ($apiProcess -and -not $apiProcess.HasExited) {
            Stop-Process -InputObject $apiProcess -ErrorAction Stop
            if (-not $apiProcess.WaitForExit(5000)) { throw 'Test API did not stop; retaining test data' }
        }
        if ($testProcess -and -not $testProcess.HasExited) {
            if ($mysqlIdentityVerified) {
                & $mysqladmin '--no-defaults' '--host=127.0.0.1' "--port=$port" '--user=root' 'shutdown' *> $null
            }
            if (-not $testProcess.WaitForExit(5000)) {
                Stop-Process -InputObject $testProcess -ErrorAction Stop
                if (-not $testProcess.WaitForExit(5000)) { throw 'Test MySQL did not stop; retaining test data' }
            }
        }
        Complete-MySqlTestFixture -Fixture $fixture -DatabaseProcess $testProcess -ApiProcess $apiProcess -KeepData:$KeepTestData
    } finally {
        foreach ($name in $savedEnvironment.Keys) {
            [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name])
        }
    }
}
