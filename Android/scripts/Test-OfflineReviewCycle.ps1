param([string]$Serial=$env:ANDROID_SERIAL,[string]$EvidenceDir)
$ErrorActionPreference='Stop'
if($Serial -notmatch '^emulator-[0-9]+$' -or -not $EvidenceDir){throw 'Serial and EvidenceDir required'}
$androidRoot=Split-Path $PSScriptRoot
$adb=Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
$r=(Resolve-Path -LiteralPath $EvidenceDir).Path
function Adb { $arguments=$args; & $adb -s $Serial @arguments; if($LASTEXITCODE -ne 0){throw "adb failed: $($arguments -join ' ')"} }
function Phase([string]$phase) {
 Adb @('shell','am','instrument','-w','-r','-e','class','com.fragpicker.android.OfflineReviewCycleDeviceTest','-e','realBackend','true','-e','knowledgeFixture','true','-e','offlineReviewPhase',$phase,'com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner') *> "$r/$phase.log"
 if(-not (Select-String -LiteralPath "$r/$phase.log" -Pattern 'OK \(1 test\)' -Quiet) -or (Select-String -LiteralPath "$r/$phase.log" -Pattern 'FAILURES!!!|INSTRUMENTATION_FAILED' -Quiet)){Get-Content -LiteralPath "$r/$phase.log";throw "$phase did not pass"}
}
function StopTarget([string]$phase) {
 Adb @('shell','am','force-stop','com.fragpicker.android') *> "$r/force-stop-$phase.log"
 & $adb -s $Serial shell pidof com.fragpicker.android >> "$r/force-stop-$phase.log"
 if($LASTEXITCODE -ne 1){throw 'Target process absence not confirmed'}
 'pidof exit=1; target process absent (expected)' | Add-Content "$r/force-stop-$phase.log"
}
$air=(& $adb -s $Serial shell settings get global airplane_mode_on).Trim()
$wifi=(& $adb -s $Serial shell settings get global wifi_on).Trim()
$data=(& $adb -s $Serial shell settings get global mobile_data).Trim()
"airplane=$air wifi=$wifi mobile_data=$data" | Set-Content "$r/radios-before.log"
try {
 Adb @('shell','cmd','connectivity','airplane-mode','disable') *> "$r/network-on.log"
 Adb @('shell','svc','wifi','enable') >> "$r/network-on.log"
 Adb @('shell','svc','data','enable') >> "$r/network-on.log"
 Start-Sleep -Seconds 3
 Adb @('install','-r',(Join-Path $androidRoot 'app/build/outputs/apk/debug/app-debug.apk')) *> "$r/install.log"
 Adb @('install','-r',(Join-Path $androidRoot 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) >> "$r/install.log"
 # Exact isolated fixture gate; remove credentials/data from previous test runs, never a production target.
 Adb @('shell','pm','clear','com.fragpicker.android') *> "$r/fixture-reset.log"
 Phase 'WRITE';StopTarget 'WRITE'
 Adb @('shell','cmd','connectivity','airplane-mode','enable') *> "$r/network-off.log"
 Adb @('shell','svc','wifi','disable') >> "$r/network-off.log"
 Adb @('shell','svc','data','disable') >> "$r/network-off.log"
 Start-Sleep -Seconds 3
 Phase 'OFFLINE';StopTarget 'OFFLINE'
 Adb @('shell','cmd','connectivity','airplane-mode','disable') *> "$r/network-reconnect.log"
 Adb @('shell','svc','wifi','enable') >> "$r/network-reconnect.log"
 Adb @('shell','svc','data','enable') >> "$r/network-reconnect.log"
 Start-Sleep -Seconds 3
 Phase 'SYNC'
 Write-Output 'WRITE=OK (1 test); OFFLINE=OK (1 test); SYNC=OK (1 test); two force-stops confirmed; real FSRS count=1; exit=0'
} finally {
 & $adb -s $Serial shell cmd connectivity airplane-mode $(if($air -eq '1'){'enable'}else{'disable'}) *> "$r/radios-restored.log"
 & $adb -s $Serial shell svc wifi $(if($wifi -eq '1'){'enable'}else{'disable'}) >> "$r/radios-restored.log"
 & $adb -s $Serial shell svc data $(if($data -eq '1'){'enable'}else{'disable'}) >> "$r/radios-restored.log"
 Start-Sleep -Seconds 2
 $a=(& $adb -s $Serial shell settings get global airplane_mode_on).Trim()
 $w=(& $adb -s $Serial shell settings get global wifi_on).Trim()
 $d=(& $adb -s $Serial shell settings get global mobile_data).Trim()
 "airplane=$a wifi=$w mobile_data=$d" | Add-Content "$r/radios-restored.log"
 if($a -ne $air -or $w -ne $wifi -or $d -ne $data){throw 'Radio preferences not restored exactly'}
}
