param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [string]$Adb = "$env:ANDROID_HOME/platform-tools/adb.exe",
    [Parameter(Mandatory=$true)][string]$OutputDirectory
)
$ErrorActionPreference='Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'This fixture runner requires an explicit emulator serial' }
$Adb=(Resolve-Path -LiteralPath $Adb).Path
$OutputDirectory=[IO.Path]::GetFullPath($OutputDirectory)
[IO.Directory]::CreateDirectory($OutputDirectory) | Out-Null
function Device([string[]]$Arguments) {
    $result=& $Adb -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Targeted emulator command failed' }
    return ($result -join "`n").Trim()
}
if ((Device @('get-state')) -ne 'device') { throw 'Selected emulator is not online' }
$before=@{}
foreach($name in @('airplane_mode_on','wifi_on','mobile_data','bluetooth_on')) {
    $before[$name]=Device @('shell','settings','get','global',$name)
    if ($before[$name] -notin @('0','1')) { throw 'Network state is not a known boolean; retain current device state' }
}
$before | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $OutputDirectory 'network-before.json') -Encoding utf8
$networkChanged=$false
try {
    $write=Device @('shell','am','instrument','-w','-r','-e','class','com.fragpicker.android.OfflineClipColdStartTest#writeBeforeHostForceStop','-e','clipStage','WRITE','com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner')
    $write | Set-Content -LiteralPath (Join-Path $OutputDirectory 'write.log') -Encoding utf8
    if ($write -match 'FAILURES!!!|INSTRUMENTATION_FAILED' -or $write -notmatch 'OK \(1 test\)' -or $write -match 'INSTRUMENTATION_STATUS_CODE: -[34]') { throw 'Offline WRITE test did not pass' }
    Device @('shell','am','force-stop','com.fragpicker.android') | Out-Null
    $networkChanged=$true
    Device @('shell','cmd','connectivity','airplane-mode','enable') | Out-Null
    Device @('shell','svc','wifi','disable') | Out-Null
    Device @('shell','svc','data','disable') | Out-Null
    Start-Sleep -Seconds 2
    if ((Device @('shell','settings','get','global','airplane_mode_on')) -ne '1' -or (Device @('shell','settings','get','global','wifi_on')) -ne '0' -or (Device @('shell','settings','get','global','mobile_data')) -ne '0') { throw 'Offline network state did not apply' }
    $connectivity=Device @('shell','dumpsys','connectivity')
    $connectivity | Set-Content -LiteralPath (Join-Path $OutputDirectory 'connectivity-off.txt') -Encoding utf8
    if ($connectivity -notmatch 'Active default network:\s*none') { throw 'An active default network remains; not an offline proof' }
    $read=Device @('shell','am','instrument','-w','-r','-e','class','com.fragpicker.android.OfflineClipColdStartTest#readAndPlayInFreshOfflineProcess','-e','clipStage','READ','com.fragpicker.android.test/androidx.test.runner.AndroidJUnitRunner')
    $read | Set-Content -LiteralPath (Join-Path $OutputDirectory 'read.log') -Encoding utf8
    if ($read -match 'FAILURES!!!|INSTRUMENTATION_FAILED' -or $read -notmatch 'OK \(1 test\)' -or $read -match 'INSTRUMENTATION_STATUS_CODE: -[34]') { throw 'Offline cold READ/play test did not pass' }
    Write-Output 'OFFLINE_CLIP_COLD_OK forceStop=REAL airplane=1 wifi=0 data=0 search=ROOM_FTS playback=ADVANCED'
} finally {
    if ($networkChanged) {
        Device @('shell','am','force-stop','com.fragpicker.android') | Out-Null
        Device @('shell','cmd','connectivity','airplane-mode',$(if($before.airplane_mode_on -eq '1'){'enable'}else{'disable'})) | Out-Null
        Device @('shell','svc','wifi',$(if($before.wifi_on -eq '1'){'enable'}else{'disable'})) | Out-Null
        Device @('shell','svc','data',$(if($before.mobile_data -eq '1'){'enable'}else{'disable'})) | Out-Null
        if ((Device @('shell','settings','get','global','bluetooth_on')) -ne $before.bluetooth_on) {
            Device @('shell','cmd','bluetooth_manager',$(if($before.bluetooth_on -eq '1'){'enable'}else{'disable'})) | Out-Null
        }
        Start-Sleep -Seconds 2
        $after=@{}
        foreach($name in $before.Keys) {$after[$name]=Device @('shell','settings','get','global',$name);if($after[$name] -ne $before[$name]) {throw 'Original network state was not restored'}}
        $after | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $OutputDirectory 'network-after.json') -Encoding utf8
        Write-Output 'NETWORK_RESTORED airplane/wifi/data/bluetooth=ORIGINAL systemVolume=NOT_MODIFIED'
    }
}
