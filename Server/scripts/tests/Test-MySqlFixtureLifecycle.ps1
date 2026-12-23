param([string]$EvidenceRoot)
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path $PSScriptRoot) 'MySqlFixtureLifecycle.ps1')
if (-not $EvidenceRoot) {
    $EvidenceRoot = Join-Path (Split-Path (Split-Path (Split-Path $PSScriptRoot))) ('.tools/fixture-lifecycle-cases-' + [guid]::NewGuid().ToString('N'))
}
New-Item -ItemType Directory -Path $EvidenceRoot -ErrorAction Stop | Out-Null
$EvidenceRoot = (Resolve-Path -LiteralPath $EvidenceRoot).Path
$cases = @()
function Assert-True($Condition,[string]$Message) { if (-not $Condition) { throw $Message } }
function Expect-Throw([scriptblock]$Action) {
    $caught = $false
    try { & $Action | Out-Null } catch { $caught = $true }
    Assert-True $caught 'Expected operation to reject this input'
}
function Fixture {
    $f = New-MySqlTestFixture -WorkspaceRoot $EvidenceRoot -MinimumFreeMB 256
    $data = Get-MySqlTestDataPath $f
    New-Item -ItemType Directory -Path $data | Out-Null
    [IO.File]::WriteAllText((Join-Path $data 'sample.txt'),'synthetic')
    [IO.File]::WriteAllText((Join-Path $f.Root 'stderr.log'),'retained test log')
    return $f
}
function Case([string]$Name,[scriptblock]$Action) {
    & $Action
    $script:cases += $Name
    Write-Output "PASS $Name"
}
$outside = Join-Path $EvidenceRoot 'outside'
New-Item -ItemType Directory -Path $outside | Out-Null
$sentinel = Join-Path $outside 'user-data-sentinel.txt'
[IO.File]::WriteAllText($sentinel,'unchanged')
Case 'default_removes_only_data_and_preserves_logs_marker_and_neighbor' {
    $f=Fixture;Complete-MySqlTestFixture $f | Out-Null
    Assert-True (-not (Test-Path (Join-Path $f.Root 'data'))) 'Data was not removed'
    Assert-True ((Get-Content (Join-Path $f.Root 'stderr.log') -Raw) -eq 'retained test log') 'Log changed'
    Assert-True (Test-Path (Join-Path $f.Root 'fixture-owner.json')) 'Owner marker removed'
    Assert-True ((Get-Content (Join-Path $f.Root 'cleanup.json') -Raw | ConvertFrom-Json).status -eq 'DATA_REMOVED') 'Receipt missing'
    Assert-True ((Get-Content $sentinel -Raw) -eq 'unchanged') 'Neighbor changed'
}
Case 'keep_data_is_explicit_and_recorded' {
    $f=Fixture;Complete-MySqlTestFixture $f -KeepData | Out-Null
    Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Kept data disappeared'
    Assert-True ((Get-Content (Join-Path $f.Root 'cleanup.json') -Raw | ConvertFrom-Json).status -eq 'DATA_RETAINED') 'Keep receipt missing'
}
Case 'repeat_cleanup_is_idempotent' { $f=Fixture;Complete-MySqlTestFixture $f | Out-Null;Complete-MySqlTestFixture $f | Out-Null }
Case 'partial_initialization_without_server_is_cleaned' { $f=Fixture;Assert-True ($f.Port -eq 0) 'Expected unstarted fixture';Complete-MySqlTestFixture $f | Out-Null }
Case 'wrong_nonce_rejects_without_deleting' {
    $f=Fixture;$f.Nonce='wrong';Expect-Throw { Complete-MySqlTestFixture $f }
    Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Rejected cleanup deleted data'
}
Case 'corrupt_owner_marker_rejects_without_deleting' {
    $f=Fixture;[IO.File]::WriteAllText((Join-Path $f.Root 'fixture-owner.json'),'{bad')
    Expect-Throw { Complete-MySqlTestFixture $f };Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Rejected cleanup deleted data'
}
Case 'moved_root_outside_test_namespace_rejects' {
    $f=Fixture;$f.Root=$outside;Expect-Throw { Complete-MySqlTestFixture $f }
    Assert-True ((Get-Content $sentinel -Raw) -eq 'unchanged') 'Outside data changed'
}
Case 'live_database_process_blocks_cleanup' {
    $f=Fixture;Expect-Throw { Complete-MySqlTestFixture $f -DatabaseProcess (Get-Process -Id $PID) }
    Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Live data removed'
}
Case 'live_api_process_blocks_cleanup' {
    $f=Fixture;Expect-Throw { Complete-MySqlTestFixture $f -ApiProcess (Get-Process -Id $PID) }
    Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Live API data removed'
}
Case 'listening_port_blocks_then_closed_port_allows_cleanup' {
    $f=Fixture;$listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$f.Port=$listener.LocalEndpoint.Port
    try { Expect-Throw { Complete-MySqlTestFixture $f };Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Listening fixture removed' }
    finally { $listener.Stop() }
    Complete-MySqlTestFixture $f | Out-Null
    Assert-True (-not (Test-Path (Join-Path $f.Root 'data'))) 'Closed fixture was not removed'
}
Case 'junction_inside_data_does_not_touch_neighbor' {
    $f=Fixture;New-Item -ItemType Junction -Path (Join-Path $f.Root 'data/linked') -Value $outside | Out-Null
    Expect-Throw { Complete-MySqlTestFixture $f }
    Assert-True ((Get-Content $sentinel -Raw) -eq 'unchanged') 'Junction target changed'
}
Case 'linked_data_root_is_rejected' {
    $f=New-MySqlTestFixture -WorkspaceRoot $EvidenceRoot -MinimumFreeMB 256
    New-Item -ItemType Junction -Path (Join-Path $f.Root 'data') -Value $outside | Out-Null
    Expect-Throw { Complete-MySqlTestFixture $f };Assert-True ((Get-Content $sentinel -Raw) -eq 'unchanged') 'Linked root target changed'
}
Case 'database_identity_accepts_only_exact_directory_and_port' {
    $f=Fixture;$f.Port=32123;$data=Get-MySqlTestDataPath $f
    Assert-MySqlTestDatabaseIdentity $f ($data.Replace('\','/')+'/') 32123
    Expect-Throw { Assert-MySqlTestDatabaseIdentity $f $data 32124 }
    Expect-Throw { Assert-MySqlTestDatabaseIdentity $f $outside 32123 }
    Assert-True (Test-Path (Join-Path $f.Root 'data/sample.txt')) 'Identity checks wrote data'
}
Case 'headroom_rejects_before_creating_a_fixture' {
    $available=([IO.DriveInfo]::new([IO.Path]::GetPathRoot($EvidenceRoot))).AvailableFreeSpace
    $required=[int][Math]::Floor($available/1MB)+1
    $before=@(Get-ChildItem (Join-Path $EvidenceRoot '.tools') -Directory).Count
    Expect-Throw { New-MySqlTestFixture -WorkspaceRoot $EvidenceRoot -MinimumFreeMB $required }
    Assert-True (@(Get-ChildItem (Join-Path $EvidenceRoot '.tools') -Directory).Count -eq $before) 'Low-space check created a directory'
}
Case 'invalid_minimum_rejects_before_initialization' { Expect-Throw { New-MySqlTestFixture -WorkspaceRoot $EvidenceRoot -MinimumFreeMB 0 } }
Case 'linked_workspace_is_rejected_before_creating_tools' {
    $target=Join-Path $EvidenceRoot 'linked-workspace-target';New-Item -ItemType Directory -Path $target | Out-Null
    $link=Join-Path $EvidenceRoot 'linked-workspace';New-Item -ItemType Junction -Path $link -Value $target | Out-Null
    Expect-Throw { New-MySqlTestFixture -WorkspaceRoot $link -MinimumFreeMB 256 }
    Assert-True (-not (Test-Path (Join-Path $target '.tools'))) 'Linked workspace was modified'
}
Case 'linked_tools_is_rejected_before_creating_fixture' {
    $workspace=Join-Path $EvidenceRoot 'linked-tools-workspace';New-Item -ItemType Directory -Path $workspace | Out-Null
    $target=Join-Path $EvidenceRoot 'linked-tools-target';New-Item -ItemType Directory -Path $target | Out-Null
    New-Item -ItemType Junction -Path (Join-Path $workspace '.tools') -Value $target | Out-Null
    Expect-Throw { New-MySqlTestFixture -WorkspaceRoot $workspace -MinimumFreeMB 256 }
    Assert-True (@(Get-ChildItem -LiteralPath $target -Force).Count -eq 0) 'Linked tools target was modified'
}
Case 'runner_parses_and_captures_every_literal_environment_assignment' {
    $runner=Get-Content (Join-Path (Split-Path $PSScriptRoot) 'Test-MySql.ps1') -Raw
    $tokens=$null;$errors=$null
    $ast=[Management.Automation.Language.Parser]::ParseInput($runner,[ref]$tokens,[ref]$errors)
    Assert-True ($errors.Count -eq 0) 'Runner parse errors'
    $begin=$runner.IndexOf('$savedEnvironment =')
    $region=$runner.Substring($begin,$runner.IndexOf('$testProcess =')-$begin)
    $captured=@([regex]::Matches($region,"'([A-Z][A-Z0-9_]+)'") | ForEach-Object{$_.Groups[1].Value})
    $assignments=$ast.FindAll({param($n) $n -is [Management.Automation.Language.AssignmentStatementAst] -and $n.Left -is [Management.Automation.Language.VariableExpressionAst] -and $n.Left.VariablePath.UserPath.StartsWith('env:')},$true)
    foreach($assignment in $assignments){Assert-True ($captured -contains $assignment.Left.VariablePath.UserPath.Substring(4)) 'Uncaptured environment assignment'}
}
Assert-True ((Get-Content $sentinel -Raw) -eq 'unchanged') 'Final neighbor sentinel changed'
[IO.File]::WriteAllText((Join-Path $EvidenceRoot 'results.json'),(@{tests=$cases.Count;failed=0;skipped=0;cases=$cases} | ConvertTo-Json -Depth 5))
Write-Output "FIXTURE_LIFECYCLE_TESTS_OK tests=$($cases.Count) failed=0 skipped=0"
