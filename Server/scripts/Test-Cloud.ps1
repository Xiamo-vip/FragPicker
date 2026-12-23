param(
    [switch]$Oss, [switch]$ParseVideo, [switch]$Chat, [switch]$Tingwu,
    [switch]$ConfirmBillable, [switch]$PlanOnly,
    [string]$EnvFile = (Join-Path (Split-Path $PSScriptRoot) '.env'),
    [string]$MediaPath, [string]$CheckpointPath, [string]$HostsFile, [string]$VideoUrl,
    [string]$EvidenceDirectory
)
$ErrorActionPreference='Stop'
$serverRoot=Split-Path $PSScriptRoot
$root=Split-Path $serverRoot
$selected=[Collections.Generic.List[string]]::new()
if($Oss){$selected.Add('OssStorageLiveIntegrationTest')}
if($ParseVideo){foreach($name in @('ParseVideoLiveIntegrationTest','MediaDownloadLiveIntegrationTest','PreviewLiveTest')){$selected.Add($name)}}
if($Chat){$selected.Add('ChatModelLiveIntegrationTest')}
if($Tingwu){$selected.Add('TingwuLiveIntegrationTest')}
if($selected.Count -eq 0){throw 'Select at least one explicit cloud gate'}
if(($Chat -or $Tingwu) -and -not $ConfirmBillable){throw 'Chat/Tingwu gate requires explicit ConfirmBillable'}
$allowed=@('PARSEVIDEO_BASE_URL','OSS_BUCKET','OSS_ENDPOINT','ALIBABA_CLOUD_ACCESS_KEY_ID','ALIBABA_CLOUD_ACCESS_KEY_SECRET','ALIBABA_CLOUD_SECURITY_TOKEN','TINGWU_APP_KEY','AI_CHAT_API_KEY','AI_CHAT_BASE_URL','AI_CHAT_MODEL')
$gates=@('OSS_TEST_ENABLED','PARSEVIDEO_TEST_BASE_URL','MEDIA_TEST_PARSEVIDEO_BASE_URL','PREVIEW_LIVE_TEST_ENABLED','PARSEVIDEO_TEST_SHARE_URL','AI_CHAT_TEST_ENABLED','TINGWU_TEST_ENABLED','TINGWU_TEST_MEDIA_PATH','TINGWU_TEST_CHECKPOINT_PATH')
$previous=@{}
foreach($name in ($allowed+$gates)){$previous[$name]=[Environment]::GetEnvironmentVariable($name)}
function Need([string]$Name){if([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($Name))){throw "Missing application variable: $Name"}}
try {
    if(Test-Path -LiteralPath $EnvFile){
        $seen=@{}
        foreach($line in [IO.File]::ReadAllLines((Resolve-Path -LiteralPath $EnvFile).Path)){
            if([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')){continue}
            if($line -notmatch '^\s*([A-Z][A-Z0-9_]*)\s*=(.*)$'){throw 'Invalid env assignment; values not logged'}
            $name=$Matches[1];$value=$Matches[2].Trim()
            if($seen.ContainsKey($name)){throw 'Duplicate env assignment; values not logged'};$seen[$name]=$true
            if($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))){$value=$value.Substring(1,$value.Length-2)}
            # Test credentials follow this explicitly selected file, without importing DB/JWT/server settings.
            if($name -in $allowed){[Environment]::SetEnvironmentVariable($name,$value)}
        }
    }
    foreach($name in $gates){[Environment]::SetEnvironmentVariable($name,$null)}
    if($VideoUrl){
        if(-not $ParseVideo){throw 'VideoUrl requires the ParseVideo gate'}
        $video=$null
        if($VideoUrl.Length -gt 4096 -or -not [Uri]::TryCreate($VideoUrl,[UriKind]::Absolute,[ref]$video) -or $video.Scheme -ne 'https' -or -not $video.Host -or $video.UserInfo -or $video.Fragment -or $video.Port -ne 443){throw 'Expected one HTTPS video share URL without credentials'}
        $hosts=[regex]::Match([IO.File]::ReadAllText((Join-Path $serverRoot 'src/main/resources/application.yml')), '(?m)^\s*allowed-hosts:\s*\$\{INGESTION_ALLOWED_HOSTS:([^}\r\n]+)\}')
        if(-not $hosts.Success -or $video.Host.ToLowerInvariant() -notin @($hosts.Groups[1].Value.Split(',') | ForEach-Object {$_.Trim().ToLowerInvariant()})){throw 'Unsupported share host; use the project default platform allowlist'}
        $env:PARSEVIDEO_TEST_SHARE_URL=$video.AbsoluteUri
    }
    if($Oss -or $Tingwu){foreach($name in @('OSS_BUCKET','OSS_ENDPOINT','ALIBABA_CLOUD_ACCESS_KEY_ID','ALIBABA_CLOUD_ACCESS_KEY_SECRET')){Need $name}}
    if($ParseVideo){Need 'PARSEVIDEO_BASE_URL';$env:PARSEVIDEO_TEST_BASE_URL=$env:PARSEVIDEO_BASE_URL;$env:MEDIA_TEST_PARSEVIDEO_BASE_URL=$env:PARSEVIDEO_BASE_URL;$env:PREVIEW_LIVE_TEST_ENABLED='true'}
    if($Oss){$env:OSS_TEST_ENABLED='true'}
    if($Chat){Need 'AI_CHAT_API_KEY';Need 'AI_CHAT_MODEL';$env:AI_CHAT_TEST_ENABLED='true'}
    if($Tingwu){
        Need 'TINGWU_APP_KEY'
        if(-not $MediaPath -or -not (Test-Path -LiteralPath $MediaPath -PathType Leaf)){throw 'Tingwu requires an existing explicit MediaPath'}
        $media=Get-Item -LiteralPath $MediaPath
        if($media.Length -lt 1 -or $media.Length -gt 5242880){throw 'Tingwu live fixture must be 1 byte..5 MiB'}
        if(-not $CheckpointPath){throw 'Tingwu requires a stable explicit CheckpointPath'}
        $checkpoint=[IO.Path]::GetFullPath($CheckpointPath)
        $parent=Split-Path $checkpoint
        if(-not (Test-Path -LiteralPath $parent -PathType Container)){throw 'Create the checkpoint parent directory first'}
        $env:TINGWU_TEST_ENABLED='true';$env:TINGWU_TEST_MEDIA_PATH=$media.FullName;$env:TINGWU_TEST_CHECKPOINT_PATH=$checkpoint
    }
    if($HostsFile){$HostsFile=(Resolve-Path -LiteralPath $HostsFile).Path}
    $plan=[ordered]@{version='CLOUD_GATE_V1';classes=@($selected);billable=([bool]($Chat -or $Tingwu));planOnly=[bool]$PlanOnly;testHostsOverride=[bool]$HostsFile;explicitVideoUrl=[bool]$VideoUrl;database='NOT_IMPORTED_OR_CONTACTED';credentials='NOT_LOGGED'}
    if($PlanOnly){$plan | ConvertTo-Json -Depth 4;return}
    if(-not $EvidenceDirectory){$EvidenceDirectory=Join-Path $root ('.fragpicker-runtime/cloud-'+[guid]::NewGuid().ToString('N'))}
    $evidence=[IO.Path]::GetFullPath($EvidenceDirectory)
    if(Test-Path -LiteralPath $evidence){throw 'EvidenceDirectory must be new; existing results are never overwritten'}
    New-Item -ItemType Directory -Path $evidence -Force | Out-Null
    $plan | ConvertTo-Json -Depth 4 | Set-Content -Encoding utf8 (Join-Path $evidence 'plan.json')
    $mavenArgs=@('-o','-f',(Join-Path $serverRoot 'pom.xml'),('-Dtest='+($selected -join ',')))
    if($HostsFile){$mavenArgs+=('-DargLine=-Djdk.net.hosts.file="'+$HostsFile.Replace('\','/')+'"')}
    $mavenArgs+='test'
    $started=[DateTime]::UtcNow
    & (Join-Path $serverRoot 'mvnw.cmd') @mavenArgs *> (Join-Path $evidence 'maven-private.log')
    $mavenExit=$LASTEXITCODE
    New-Item -ItemType Directory -Path (Join-Path $evidence 'results') | Out-Null
    $rows=@()
    foreach($name in $selected){
        $matches=@(Get-ChildItem (Join-Path $serverRoot 'target/surefire-reports') -Filter "TEST-*.$name.xml" | Where-Object {$_.LastWriteTimeUtc -ge $started})
        if($matches.Count -ne 1){throw 'Cloud gate lacks exactly one fresh XML per selected class'}
        Copy-Item -LiteralPath $matches[0].FullName -Destination (Join-Path $evidence 'results')
        [xml]$xml=[IO.File]::ReadAllText($matches[0].FullName)
        $suite=$xml.testsuite
        $rows+=@{class=$name;tests=[int]$suite.tests;failures=[int]$suite.failures;errors=[int]$suite.errors;skipped=[int]$suite.skipped}
    }
    $passed=$mavenExit -eq 0 -and @($rows | Where-Object {$_.tests -le 0 -or $_.failures -ne 0 -or $_.errors -ne 0 -or $_.skipped -ne 0}).Count -eq 0
    $summary=@{version='CLOUD_GATE_V1';passed=$passed;mavenExit=$mavenExit;results=$rows;database='NOT_IMPORTED_OR_CONTACTED';evidenceDirectory=$evidence}
    $summary | ConvertTo-Json -Depth 5 | Set-Content -Encoding utf8 (Join-Path $evidence 'summary.json')
    $summary | ConvertTo-Json -Depth 5
    if(-not $passed){throw 'Cloud gate not passed; inspect private evidence, values not printed'}
} finally {foreach($name in $previous.Keys){[Environment]::SetEnvironmentVariable($name,$previous[$name])}}
