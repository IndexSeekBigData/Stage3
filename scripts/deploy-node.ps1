#requires -Version 7.0
param([Parameter(Mandatory)][string]$JarPath, [Parameter(Mandatory)][string]$Config,
      [Parameter(Mandatory)][string]$Destination, [string]$JavaExe = 'java')
. "$PSScriptRoot/worker-common.ps1"
$values = Get-WorkerConfiguration $JarPath $Config $JavaExe
$dest = [IO.Path]::GetFullPath($Destination)
if ((Test-Path -LiteralPath $dest) -and @(Get-ChildItem -LiteralPath $dest -Force).Count -gt 0) { throw 'Destination must be new or empty' }
[IO.Directory]::CreateDirectory($dest) | Out-Null
Copy-Item -LiteralPath (Resolve-Path -LiteralPath $JarPath).Path -Destination (Join-Path $dest 'inverseek-worker.jar')
foreach ($file in @('worker-common.ps1','start-worker.ps1','stop-worker.ps1')) { Copy-Item -LiteralPath (Join-Path $PSScriptRoot $file) -Destination $dest }
$values['paths.data'] = 'data'
if ($values.ContainsKey('cluster.config')) {
    Copy-Item -LiteralPath $values['cluster.config'] -Destination (Join-Path $dest 'cluster.properties')
    $values['cluster.config'] = 'cluster.properties'
}
Write-WorkerProperties $values (Join-Path $dest 'node.properties')
$manifest = foreach ($file in (Get-ChildItem -LiteralPath $dest -File | Sort-Object Name)) {
    @{file=$file.Name; sha256=(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
}
@{schema_version=1; host_id=$values['host.id']; worker_id=$values['worker.id']; files=@($manifest)} | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $dest 'bundle-manifest.json') -Encoding utf8
"Prepared portable bundle: $dest"
