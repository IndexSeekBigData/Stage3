#requires -Version 7.0
param([Parameter(Mandatory)][string]$DataDirectory)
. "$PSScriptRoot/worker-common.ps1"
$data = (Resolve-Path -LiteralPath $DataDirectory).Path
$guard = [IO.File]::Open((Join-Path $data 'launcher.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
try {
    $registry = Join-Path $data 'launcher-process.json'
    if (!(Test-Path -LiteralPath $registry)) { throw 'No launcher record in this directory' }
    $record = Get-Content -LiteralPath $registry -Raw | ConvertFrom-Json -AsHashtable
    if (Test-WorkerProcess $record) {
        Stop-Process -Id ([int]$record.pid)
        Wait-Process -Id ([int]$record.pid) -Timeout 15 -ErrorAction SilentlyContinue
        if (Get-Process -Id ([int]$record.pid) -ErrorAction SilentlyContinue) { throw 'Worker did not exit' }
        "Stopped worker instance $($record.worker_instance_id)"
    } else { 'Recorded worker has already exited' }
} finally { $guard.Dispose() }
