param([Parameter(Mandatory)][string]$RunDirectory,[ValidateSet('SUBMIT','VERIFY')][string]$Phase='SUBMIT',[string]$Serial=$env:ANDROID_SERIAL,[switch]$SkipBuild,[switch]$SkipInstall,[ValidateRange(5000,86400000)][long]$MinimumStartMs=5000,[switch]$CompileForEmulator)
$ErrorActionPreference='Stop'
$android=Split-Path $PSScriptRoot;$root=Split-Path $android
$r=(Resolve-Path -LiteralPath $RunDirectory).Path
$private=[IO.Path]::GetFullPath((Join-Path $root '.fragpicker-runtime'))+[IO.Path]::DirectorySeparatorChar
if(-not $r.StartsWith($private,[StringComparison]::OrdinalIgnoreCase) -or $Serial -notmatch '^emulator-[0-9]+$'){throw 'Core gate requires private workspace run directory and an emulator'}
$statePath=Join-Path $r 'state-private.json';$state=Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json -AsHashtable
if($state.version -ne 'CORE_CHAIN_V1' -or $state.username -notmatch '^core_[a-f0-9]{12}$' -or $state.ownerFloor -lt 1000000000000 -or $state.httpPort -lt 1024 -or $state.httpPort -gt 65535){throw 'Invalid core run metadata'}
if($Phase -eq 'SUBMIT' -and $state.fragmentId){throw 'Existing fragment checkpoint: use capture/VERIFY; no new submission permitted'}
if($Phase -eq 'VERIFY' -and ($state.phase -ne 'API_VERIFIED' -or -not $state.fragmentId)){throw 'API evidence must be verified before Android playback gate'}
$credentials=Get-Content -Raw -LiteralPath (Join-Path $r 'account-private.json') | ConvertFrom-Json
if($credentials.username -ne $state.username){throw 'Core account metadata mismatch'}
$live=(& python (Join-Path $root 'Server/scripts/CoreChain.py') status --run-dir $r) | ConvertFrom-Json
if($LASTEXITCODE -ne 0 -or -not $live.processes.mysql -or -not $live.processes.java -or -not $live.processes.media){throw 'Core services are not verified live; no automatic restart/submission'}
$env:ANDROID_HOME='D:/Android/Sdk';$env:ANDROID_SERIAL=$Serial
$stamp=[DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfff')
$log=Join-Path $r ("android-$Phase-$stamp-private.log")
if(-not $SkipBuild){
 & (Join-Path $android 'gradlew.bat') -p $android --offline "-PAPI_BASE_URL=http://10.0.2.2:$($state.httpPort)" :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $r "android-$Phase-$stamp-build.log")
 if($LASTEXITCODE -ne 0){throw 'Core Android build failed; see private build evidence'}
}
$adb=Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
function Adb { $arguments=$args; & $adb -s $Serial @arguments; if($LASTEXITCODE -ne 0){throw 'Core adb command failed'} }
if($SkipInstall){
 foreach($pair in @(@('com.fragpicker.android','app/build/outputs/apk/debug/app-debug.apk'),@('com.fragpicker.android.test','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))){
  $packagePath=Adb @('shell','pm','path',$pair[0])
  if(@($packagePath).Count -ne 1 -or $packagePath -notmatch '^package:(/data/app/.+/base\.apk)$'){throw 'Installed package path not verified'}
  $installed=Join-Path $r ($pair[0]+'.installed.apk')
  Adb @('pull',$Matches[1].Trim(),$installed) *> (Join-Path $r "$($pair[0])-hash-pull.log")
  if((Get-FileHash -LiteralPath $installed).Hash -ne (Get-FileHash -LiteralPath (Join-Path $android $pair[1])).Hash){throw 'Installed APK differs from current built artifact'}
 }
}else{
 Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) *> (Join-Path $r "android-$Phase-$stamp-install.log")
 Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) >> (Join-Path $r "android-$Phase-$stamp-install.log")
}
if($CompileForEmulator){
 foreach($package in @('com.fragpicker.android','com.fragpicker.android.test')){
  $result=Adb @('shell','cmd','package','compile','-m','speed','-f',$package)
  $result >> (Join-Path $r "android-$Phase-$stamp-aot.log")
  if(($result -join "`n").Trim() -ne 'Success'){throw 'Emulator package compilation did not report Success'}
 }
}
if(-not $state.androidInitialized){
 if($Phase -ne 'SUBMIT'){throw 'Initial app reset belongs only to SUBMIT'}
 Adb @('shell','pm','clear','com.fragpicker.android') *> (Join-Path $r 'android-initial-reset.log')
 $state.androidInitialized=$true
 $tmp=Join-Path $r 'state-private.android.tmp';[IO.File]::WriteAllText($tmp,($state | ConvertTo-Json -Depth 10));Move-Item -LiteralPath $tmp -Destination $statePath -Force
}
$arguments=@('shell','am','instrument','-w','-r','-e','class','com.fragpicker.android.CoreCloudDeviceIntegrationTest','-e','realBackend','true','-e','coreCloud','true','-e','corePhase',$Phase,'-e','coreUser',$state.username,'-e','corePassword',$credentials.password,'-e','coreInstance',$state.serverInstanceId,'-e','coreOwnerFloor',"$($state.ownerFloor)",'-e','coreSource',$state.sourceUrl,'-e','coreMinimumStart',"$MinimumStartMs")
if($state.fragmentId){$arguments+=@('-e','coreFragment',"$($state.fragmentId)")}
$arguments+='com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner'
Adb @arguments *> $log
if(-not(Select-String -LiteralPath $log -Pattern 'OK \(1 test\)' -Quiet) -or (Select-String -LiteralPath $log -Pattern 'FAILURES!!!|INSTRUMENTATION_FAILED' -Quiet)){throw "Core Android $Phase gate not passed; state/log retained, no resubmission"}
if($Phase -eq 'SUBMIT'){$state=Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json -AsHashtable;$state.androidSubmitted=$true;$tmp=Join-Path $r 'state-private.android.tmp';[IO.File]::WriteAllText($tmp,($state | ConvertTo-Json -Depth 10));Move-Item -LiteralPath $tmp -Destination $statePath -Force}
Select-String -LiteralPath $log -Pattern '^INSTRUMENTATION_STATUS: coreEvidence=' | ForEach-Object {$_.Line}
Write-Output "CORE_ANDROID_$Phase`: OK (1 test); durable server/app state retained; exit=0"
