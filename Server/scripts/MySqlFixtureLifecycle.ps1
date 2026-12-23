# Lifecycle only for a fresh, explicitly-owned local test fixture; never sweeps older runs.
function Assert-MySqlTestHeadroom {
    param([Parameter(Mandatory)][string]$WorkspaceRoot,
          [ValidateRange(256,1048576)][int]$MinimumFreeMB = 2048)
    $root = [IO.Path]::GetFullPath($WorkspaceRoot)
    if (-not (Test-Path -LiteralPath $root -PathType Container)) { throw 'Test workspace does not exist' }
    $available = ([IO.DriveInfo]::new([IO.Path]::GetPathRoot($root))).AvailableFreeSpace
    if ($available -lt ([long]$MinimumFreeMB * 1MB)) {
        throw "Test disk headroom insufficient: require $MinimumFreeMB MiB before creating or building a fixture"
    }
}

function Get-MySqlTestDataPath {
    param([Parameter(Mandatory)]$Fixture)
    $workspace = [IO.Path]::GetFullPath([string]$Fixture.WorkspaceRoot).TrimEnd([char[]]@('\','/'))
    $tools = Join-Path $workspace '.tools'
    $root = [IO.Path]::GetFullPath([string]$Fixture.Root)
    if ([IO.Path]::GetDirectoryName($root) -ne $tools -or
        [IO.Path]::GetFileName($root) -notmatch '^mysql-test-[a-f0-9]{32}$') { throw 'Unbounded MySQL test fixture' }
    foreach ($path in @($workspace,$tools,$root)) {
        $item = Get-Item -LiteralPath $path -ErrorAction Stop
        if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Linked or invalid fixture root' }
    }
    $marker = Get-Content -LiteralPath (Join-Path $root 'fixture-owner.json') -Raw | ConvertFrom-Json
    if ($marker.version -cne 'FRAGPICKER_MYSQL_TEST_V1' -or $marker.nonce -cne $Fixture.Nonce -or
        $marker.root -cne $Fixture.Root -or $marker.workspaceRoot -cne $Fixture.WorkspaceRoot) { throw 'Fixture ownership mismatch' }
    $data = [IO.Path]::GetFullPath((Join-Path $root 'data'))
    if (-not $data.StartsWith($root + [IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) { throw 'Unbounded fixture data' }
    return $data
}

function New-MySqlTestFixture {
    param([Parameter(Mandatory)][string]$WorkspaceRoot,
          [ValidateRange(256,1048576)][int]$MinimumFreeMB = 2048)
    Assert-MySqlTestHeadroom -WorkspaceRoot $WorkspaceRoot -MinimumFreeMB $MinimumFreeMB
    $workspace = (Resolve-Path -LiteralPath $WorkspaceRoot).Path.TrimEnd([char[]]@('\','/'))
    if ($workspace -eq [IO.Path]::GetPathRoot($workspace).TrimEnd([char[]]@('\','/'))) { throw 'Filesystem root is not a test workspace' }
    if ((Get-Item -LiteralPath $workspace).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Linked fixture workspace' }
    $tools = Join-Path $workspace '.tools'
    if (-not (Test-Path -LiteralPath $tools)) { New-Item -ItemType Directory -Path $tools -ErrorAction Stop | Out-Null }
    foreach ($path in @($workspace,$tools)) {
        $item = Get-Item -LiteralPath $path
        if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Linked or invalid fixture workspace' }
    }
    $root = Join-Path $tools ('mysql-test-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $root -ErrorAction Stop | Out-Null
    $fixture = [pscustomobject]@{ WorkspaceRoot=$workspace; Root=$root; Nonce=[guid]::NewGuid().ToString('N'); Port=0 }
    $marker = @{ version='FRAGPICKER_MYSQL_TEST_V1'; workspaceRoot=$workspace; root=$root; nonce=$fixture.Nonce }
    [IO.File]::WriteAllText((Join-Path $root 'fixture-owner.json'),($marker | ConvertTo-Json),[Text.UTF8Encoding]::new($false))
    [void](Get-MySqlTestDataPath -Fixture $fixture)
    return $fixture
}

function Assert-MySqlTestDatabaseIdentity {
    param([Parameter(Mandatory)]$Fixture,[Parameter(Mandatory)][string]$ReportedDirectory,
          [Parameter(Mandatory)][int]$ReportedPort)
    $expected = Get-MySqlTestDataPath -Fixture $Fixture
    $actual = [IO.Path]::GetFullPath($ReportedDirectory.TrimEnd([char[]]@('\','/')))
    if ($Fixture.Port -lt 1024 -or $ReportedPort -ne $Fixture.Port -or
        -not $actual.Equals($expected,[StringComparison]::OrdinalIgnoreCase)) { throw 'Test database identity mismatch; no schema writes allowed' }
}

function Complete-MySqlTestFixture {
    param([Parameter(Mandatory)]$Fixture,$DatabaseProcess=$null,$ApiProcess=$null,[switch]$KeepData)
    $data = Get-MySqlTestDataPath -Fixture $Fixture
    foreach ($process in @($DatabaseProcess,$ApiProcess)) {
        if ($null -ne $process -and -not $process.HasExited) { throw 'Fixture process is still live; retaining test data' }
    }
    if ($Fixture.Port -gt 0) {
        $client = [Net.Sockets.TcpClient]::new()
        try {
            $connect = $client.ConnectAsync('127.0.0.1',[int]$Fixture.Port)
            try { $finished = $connect.Wait(5000) }
            catch [AggregateException] {
                if ($_.Exception.InnerException -isnot [Net.Sockets.SocketException] -or
                    $_.Exception.InnerException.SocketErrorCode -ne [Net.Sockets.SocketError]::ConnectionRefused) { throw }
                $finished = $true
            }
            if (-not $finished -or $client.Connected) { throw 'Fixture port is not proven closed; retaining test data' }
        } finally { $client.Dispose() }
    }
    if (Test-Path -LiteralPath $data) {
        $item = Get-Item -LiteralPath $data
        if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Linked or invalid fixture data' }
        if (@(Get-ChildItem -LiteralPath $data -Recurse -Force -Attributes ReparsePoint -ErrorAction Stop).Count -gt 0) { throw 'Linked fixture child; retaining test data' }
    }
    if (-not $KeepData -and (Test-Path -LiteralPath $data)) {
        # Both the absolute bound and ownership/process checks above precede this one native deletion.
        Remove-Item -LiteralPath $data -Recurse -ErrorAction Stop
    }
    $status = if ($KeepData) { 'DATA_RETAINED' } else { 'DATA_REMOVED' }
    $receipt = @{ version=1; status=$status; port=$Fixture.Port; finishedAt=[DateTime]::UtcNow.ToString('o') }
    [IO.File]::WriteAllText((Join-Path $Fixture.Root 'cleanup.json'),($receipt | ConvertTo-Json),[Text.UTF8Encoding]::new($false))
    Write-Output "MYSQL_TEST_$status logs=$($Fixture.Root)"
}
