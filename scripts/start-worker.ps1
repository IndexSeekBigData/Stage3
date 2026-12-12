#requires -Version 7.0
param([Parameter(Mandatory)][string]$JarPath, [Parameter(Mandatory)][string]$Config,
      [string]$JavaExe = 'java', [ValidateRange(128,65536)][int]$HeapMiB = 512)
. "$PSScriptRoot/worker-common.ps1"
$jar = (Resolve-Path -LiteralPath $JarPath).Path
$values = Get-WorkerConfiguration $jar $Config $JavaExe
$data = [string]$values['paths.data']
[IO.Directory]::CreateDirectory($data) | Out-Null
$guard = [IO.File]::Open((Join-Path $data 'launcher.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$child = $null
try {
    $registry = Join-Path $data 'launcher-process.json'
    if (Test-Path -LiteralPath $registry) {
        $old = Get-Content -LiteralPath $registry -Raw | ConvertFrom-Json -AsHashtable
        if (Test-WorkerProcess $old) { throw 'This worker is already running' }
    }
    # Cache the exact artifact so rebuilding target/ cannot change a live process record.
    $sha = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant()
    $artifacts = Join-Path $data 'artifacts'; [IO.Directory]::CreateDirectory($artifacts) | Out-Null
    $cached = Join-Path $artifacts "$sha.jar"
    if (!(Test-Path -LiteralPath $cached)) { Copy-Item -LiteralPath $jar -Destination $cached }
    if ((Get-FileHash -LiteralPath $cached -Algorithm SHA256).Hash.ToLowerInvariant() -ne $sha) { throw 'Cached artifact checksum mismatch' }
    $logs = Join-Path $data ('logs/' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfff') + '-' + [guid]::NewGuid().ToString('N'))
    [IO.Directory]::CreateDirectory($logs) | Out-Null
    $snapshot = Join-Path $logs 'node.properties'; Write-WorkerProperties $values $snapshot
    $arguments = @("-Xms128m", "-Xmx${HeapMiB}m", '-jar', (Quote-WorkerArgument $cached), '--config', (Quote-WorkerArgument $snapshot))
    $launch = @{FilePath=$JavaExe; ArgumentList=$arguments; PassThru=$true; RedirectStandardOutput=(Join-Path $logs 'worker.jsonl'); RedirectStandardError=(Join-Path $logs 'stderr.log')}
    if ($IsWindows) { $launch.WindowStyle = 'Hidden' }
    $child = Start-Process @launch
    $deadline = [DateTime]::UtcNow.AddSeconds(30); $state = $null
    do {
        $child.Refresh(); if ($child.HasExited) { throw "Worker exited; see $logs/stderr.log" }
        $runtime = Join-Path $data 'runtime.json'
        if (Test-Path -LiteralPath $runtime) {
            $candidate = Get-Content -LiteralPath $runtime -Raw | ConvertFrom-Json -AsHashtable
            if ([long]$candidate.pid -eq $child.Id) {
                $bind = [string]$values['bind.host']; if ($bind -eq '0.0.0.0') { $bind = '127.0.0.1' }; if ($bind -in @('::','[::]')) { $bind = '[::1]' }
                if ($bind.Contains(':') -and !$bind.StartsWith('[')) { $bind = "[$bind]" }
                $health = Invoke-RestMethod "http://${bind}:$($candidate.ports.admin)/internal/health" -TimeoutSec 2
                if ($health.worker_instance_id -eq $candidate.worker_instance_id) { $state = $candidate; break }
            }
        }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    if (!$state) { throw "Worker did not become live; see $logs" }
    $record = @{pid=$child.Id; start_ticks=$child.StartTime.ToUniversalTime().Ticks.ToString(); worker_instance_id=$state.worker_instance_id; jar=$cached; config=$snapshot; artifact_sha256=$sha; logs=$logs; data_directory=$data}
    $pending = "$registry.tmp"; $record | ConvertTo-Json | Set-Content -LiteralPath $pending -Encoding utf8
    Move-Item -LiteralPath $pending -Destination $registry -Force
    $record | ConvertTo-Json
} catch {
    # Only the Process object created by this invocation can be terminated here.
    if ($null -ne $child -and !$child.HasExited) { $child.Kill(); $child.WaitForExit() }
    throw
} finally { $guard.Dispose() }
