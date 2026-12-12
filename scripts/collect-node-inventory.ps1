#requires -Version 7.0
param([Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$')][string]$HostId,
      [Parameter(Mandatory)][string]$OutputPath, [string[]]$Peers = @(), [int[]]$Ports = @(7001,7002,7003,7100),
      [string]$JavaExe='java')
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$notes = [Collections.Generic.List[string]]::new()
$ram = $null; $physicalCores = $null
try {
    if ($IsWindows) {
        $ram = [long](Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory
        $physicalCores = [int]((Get-CimInstance Win32_Processor | Measure-Object NumberOfCores -Sum).Sum)
    } elseif ($IsLinux) {
        $line = Get-Content /proc/meminfo | Where-Object { $_ -match '^MemTotal:' }
        $ram = [long]([regex]::Match($line,'\d+').Value) * 1024
    } else { $notes.Add('Physical RAM/core collection is not implemented for this OS') }
} catch { $notes.Add("Hardware collection failed: $($_.Exception.Message)") }
$java = $null
try { $java = (& $JavaExe -version 2>&1 | Out-String).Trim(); if ($LASTEXITCODE -ne 0) { $notes.Add('Java command failed') } }
catch { $notes.Add('Java executable unavailable') }
$network = @([Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces() | ForEach-Object {
    @{name=$_.Name; status=$_.OperationalStatus.ToString(); speed_bps=$_.Speed; addresses=@($_.GetIPProperties().UnicastAddresses | ForEach-Object {$_.Address.ToString()})}
})
if ($Peers.Count -gt 4 -or $Ports.Count -gt 8) { throw 'Limit probes to four peers and eight ports' }
$probes = foreach ($peer in $Peers) { foreach ($port in $Ports) {
    if ($port -lt 1 -or $port -gt 65535) { throw 'Invalid probe port' }
    $tcp=[Net.Sockets.TcpClient]::new(); $ok=$false
    try { $task=$tcp.ConnectAsync($peer,$port); $ok=$task.Wait(1500) -and $tcp.Connected } catch { $ok=$false } finally { $tcp.Dispose() }
    @{peer=$peer; port=$port; reachable=$ok}
} }
$disks = @([IO.DriveInfo]::GetDrives() | Where-Object IsReady | ForEach-Object { @{name=$_.Name; total_bytes=$_.TotalSize; free_bytes=$_.AvailableFreeSpace} })
$report=@{schema_version=1; collected_at=[DateTime]::UtcNow.ToString('o'); host_id=$HostId; machine_hostname=[Environment]::MachineName;
    os=[Runtime.InteropServices.RuntimeInformation]::OSDescription; architecture=[Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString();
    physical_ram_bytes=$ram; physical_cores=$physicalCores; logical_processors=[Environment]::ProcessorCount; powershell=$PSVersionTable.PSVersion.ToString();
    java=$java; interfaces=$network; disks=$disks; tcp_probes=@($probes); notes=@($notes)}
$path=[IO.Path]::GetFullPath($OutputPath); [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path)) | Out-Null
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $path -Encoding utf8
"Inventory recorded: $path"
