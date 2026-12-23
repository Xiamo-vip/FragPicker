param([string]$CloudScript=(Join-Path $PSScriptRoot '../Test-Cloud.ps1'))
$ErrorActionPreference='Stop'
$scriptPath=(Resolve-Path -LiteralPath $CloudScript).Path
$root=Split-Path (Split-Path (Split-Path $PSScriptRoot))
$temp=Join-Path $root ('.tools/cloud-harness-test-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $temp -Force | Out-Null
$config=Join-Path $temp 'fixture.env'
[IO.File]::WriteAllLines($config,@('OSS_BUCKET=fixture-bucket','OSS_ENDPOINT=oss-cn-shenzhen.aliyuncs.com','ALIBABA_CLOUD_ACCESS_KEY_ID=fixture-id','ALIBABA_CLOUD_ACCESS_KEY_SECRET=fixture-secret-never-echo','TINGWU_APP_KEY=fixture-app','AI_CHAT_API_KEY=fixture-chat-never-echo','AI_CHAT_MODEL=fixture-model','PARSEVIDEO_BASE_URL=https://parser.example.com','DB_URL=jdbc:mysql://fixture-do-not-contact','DB_PASSWORD=fixture-db-never-import'))
$media=Join-Path $temp 'speech.mp4';[IO.File]::WriteAllBytes($media,[byte[]](1,2,3))
$checkpoint=Join-Path $temp 'checkpoint.json'
$evidence=Join-Path $temp 'no-plan-output'
$names=@('OSS_BUCKET','OSS_ENDPOINT','ALIBABA_CLOUD_ACCESS_KEY_ID','ALIBABA_CLOUD_ACCESS_KEY_SECRET','ALIBABA_CLOUD_SECURITY_TOKEN','TINGWU_APP_KEY','AI_CHAT_API_KEY','AI_CHAT_BASE_URL','AI_CHAT_MODEL','PARSEVIDEO_BASE_URL','DB_URL','DB_PASSWORD','OSS_TEST_ENABLED','PARSEVIDEO_TEST_BASE_URL','MEDIA_TEST_PARSEVIDEO_BASE_URL','PREVIEW_LIVE_TEST_ENABLED','PARSEVIDEO_TEST_SHARE_URL','AI_CHAT_TEST_ENABLED','TINGWU_TEST_ENABLED','TINGWU_TEST_MEDIA_PATH','TINGWU_TEST_CHECKPOINT_PATH')
$saved=@{};foreach($n in $names){$saved[$n]=[Environment]::GetEnvironmentVariable($n);[Environment]::SetEnvironmentVariable($n,$null)}
$count=0
function Assert([bool]$Value){if(-not $Value){throw 'Cloud harness assertion failed'};$script:count++}
function Reject([scriptblock]$Action){$failed=$false;try{& $Action | Out-Null}catch{$failed=$true};Assert $failed}
try {
    Reject {& $scriptPath -PlanOnly -EnvFile $config}
    Reject {& $scriptPath -Chat -PlanOnly -EnvFile $config}
    Reject {& $scriptPath -Tingwu -PlanOnly -EnvFile $config}
    $env:DB_URL='unchanged-existing-db';$env:DB_PASSWORD='unchanged-existing-password';$env:AI_CHAT_API_KEY='unchanged-original-key';$env:TINGWU_TEST_ENABLED='unchanged-gate'
    $text=(& $scriptPath -Oss -ParseVideo -Chat -Tingwu -ConfirmBillable -PlanOnly -EnvFile $config -MediaPath $media -CheckpointPath $checkpoint -EvidenceDirectory $evidence) -join "`n"
    $plan=$text | ConvertFrom-Json
    Assert ($plan.classes.Count -eq 6)
    Assert ($plan.billable -and $plan.planOnly -and -not $plan.testHostsOverride)
    Assert ($plan.database -eq 'NOT_IMPORTED_OR_CONTACTED')
    Assert ($text -notmatch 'fixture-secret-never-echo|fixture-chat-never-echo|fixture-db-never-import')
    Assert ($env:DB_URL -eq 'unchanged-existing-db' -and $env:DB_PASSWORD -eq 'unchanged-existing-password')
    Assert ($env:AI_CHAT_API_KEY -eq 'unchanged-original-key' -and $env:TINGWU_TEST_ENABLED -eq 'unchanged-gate')
    Assert (-not (Test-Path -LiteralPath $evidence))
    Assert (-not (Test-Path -LiteralPath $checkpoint))
    $oss=(& $scriptPath -Oss -PlanOnly -EnvFile $config) | ConvertFrom-Json
    Assert ($oss.classes.Count -eq 1 -and $oss.classes[0] -eq 'OssStorageLiveIntegrationTest' -and -not $oss.billable)
    Reject {& $scriptPath -Tingwu -ConfirmBillable -PlanOnly -EnvFile $config -MediaPath $media}
    Reject {& $scriptPath -Tingwu -ConfirmBillable -PlanOnly -EnvFile $config -CheckpointPath $checkpoint -MediaPath (Join-Path $temp 'missing.mp4')}
    $large=Join-Path $temp 'large.mp4';$stream=[IO.File]::Create($large);try{$stream.SetLength(5242881)}finally{$stream.Dispose()}
    Reject {& $scriptPath -Tingwu -ConfirmBillable -PlanOnly -EnvFile $config -CheckpointPath $checkpoint -MediaPath $large}
    $duplicate=Join-Path $temp 'duplicate.env';"OSS_BUCKET=x`nOSS_BUCKET=y" | Set-Content -Encoding utf8 $duplicate
    Reject {& $scriptPath -Oss -PlanOnly -EnvFile $duplicate}
    Assert ($env:AI_CHAT_API_KEY -eq 'unchanged-original-key')
    $invalid=Join-Path $temp 'invalid.env';'bad secret assignment never print' | Set-Content -Encoding utf8 $invalid
    Reject {& $scriptPath -Oss -PlanOnly -EnvFile $invalid}
    $absent=Join-Path $temp 'absent.env';$env:OSS_BUCKET=$null
    Reject {& $scriptPath -Oss -PlanOnly -EnvFile $absent}
    $env:PARSEVIDEO_TEST_SHARE_URL='unchanged-source'
    $urlPlan=(& $scriptPath -ParseVideo -PlanOnly -EnvFile $config -VideoUrl 'https://v.douyin.com/fixture/') | ConvertFrom-Json
    Assert ($urlPlan.explicitVideoUrl -and $urlPlan.classes.Count -eq 3)
    Assert ($env:PARSEVIDEO_TEST_SHARE_URL -eq 'unchanged-source')
    Reject {& $scriptPath -Oss -PlanOnly -EnvFile $config -VideoUrl 'https://v.douyin.com/fixture/'}
    foreach($url in @('http://v.douyin.com/fixture/','https://u:p@v.douyin.com/fixture/','https://v.douyin.com/fixture/#x','https://v.douyin.com:8443/fixture/','https://127.0.0.1/','https://internal.local/')){Reject {& $scriptPath -ParseVideo -PlanOnly -EnvFile $config -VideoUrl $url}}
    Write-Output "Cloud harness plan/validation: $count assertions passed; no database/provider calls; exit=0"
} finally {
    foreach($n in $saved.Keys){[Environment]::SetEnvironmentVariable($n,$saved[$n])}
    $resolved=[IO.Path]::GetFullPath($temp);$parent=[IO.Path]::GetFullPath((Join-Path $root '.tools'))
    if((Split-Path $resolved) -ne $parent -or (Split-Path $resolved -Leaf) -notmatch '^cloud-harness-test-[a-f0-9]{32}$'){throw 'Unexpected fixture cleanup path'}
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
