# Shared helpers for local process ownership. Requires PowerShell 7 or later.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
function Get-WorkerConfiguration([string]$JarPath, [string]$Config, [string]$JavaExe) {
    $jar = (Resolve-Path -LiteralPath $JarPath).Path
    $file = (Resolve-Path -LiteralPath $Config).Path
    $lines = & $JavaExe -jar $jar --check-config $file
    if ($LASTEXITCODE -ne 0) { throw 'Worker configuration validation failed' }
    return ($lines -join "`n" | ConvertFrom-Json -AsHashtable)
}
function Write-WorkerProperties([hashtable]$Values, [string]$Path) {
    $lines = foreach ($key in ($Values.Keys | Sort-Object)) {
        $value = ([string]$Values[$key]).Replace('\','\\').Replace("`r",'\r').Replace("`n",'\n').Replace('=','\=').Replace(':','\:')
        "$key=$value"
    }
    [IO.File]::WriteAllLines($Path, [string[]]$lines, [Text.UTF8Encoding]::new($false))
}
function Test-WorkerProcess([hashtable]$Record) {
    $process = Get-Process -Id ([int]$Record.pid) -ErrorAction SilentlyContinue
    if (!$process) { return $false }
    if ($process.StartTime.ToUniversalTime().Ticks.ToString() -ne [string]$Record.start_ticks) { throw 'PID has been reused; refusing to control it' }
    # A start-time check alone is not enough: verify both launch arguments as well.
    if ($IsWindows) {
        $command = (Get-CimInstance Win32_Process -Filter "ProcessId=$($Record.pid)").CommandLine
    } elseif ($IsLinux) {
        $command = [Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes("/proc/$($Record.pid)/cmdline")).Replace([char]0,' ')
    } else { throw 'Automatic process control supports Windows/Linux; use the foreground Java command on this OS' }
    if (!$command -or !$command.Contains([string]$Record.jar) -or !$command.Contains([string]$Record.config)) {
        throw 'Process arguments do not match this launcher record; refusing to control it'
    }
    return $true
}
function Quote-WorkerArgument([string]$Value) {
    if ($Value.Contains('"') -or $Value.EndsWith('\')) { throw 'Unsupported quote/trailing backslash in launch path' }
    return '"' + $Value + '"'
}
