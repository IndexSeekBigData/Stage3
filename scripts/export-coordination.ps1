#requires -Version 7.0
param([Parameter(Mandatory)][uri]$ConsulUrl,[Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9][A-Za-z0-9_/-]{0,100}$')][string]$Namespace,
      [Parameter(Mandatory)][string]$OutputDirectory,[switch]$IncludeSnapshot)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
if($Namespace.Contains('..') -or $Namespace.EndsWith('/')) { throw 'Invalid namespace' }
if($ConsulUrl.Scheme -notin @('http','https') -or $ConsulUrl.UserInfo) { throw 'Expected HTTP(S) Consul URL without credentials' }
$dest=[IO.Path]::GetFullPath($OutputDirectory)
if((Test-Path -LiteralPath $dest) -and @(Get-ChildItem -LiteralPath $dest -Force).Count) { throw 'Export directory must be new or empty' }
[IO.Directory]::CreateDirectory($dest) | Out-Null
$headers=@{}; if($env:CONSUL_HTTP_TOKEN) { $headers['X-Consul-Token']=$env:CONSUL_HTTP_TOKEN }
$response=Invoke-WebRequest ($ConsulUrl.AbsoluteUri.TrimEnd('/')+"/v1/kv/$Namespace/?recurse&consistent") -Headers $headers -TimeoutSec 15
[IO.File]::WriteAllText((Join-Path $dest 'coordination.json'),$response.Content,[Text.UTF8Encoding]::new($false))
$entries=$response.Content | ConvertFrom-Json
$receipts=@(foreach($entry in $entries) { if($entry.Key.StartsWith("$Namespace/receipts/")) {
    [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($entry.Value)) | ConvertFrom-Json
} })
$receipts | ConvertTo-Json -Depth 30 -AsArray | Set-Content -LiteralPath (Join-Path $dest 'confirmations.json') -Encoding utf8
if($IncludeSnapshot) { Invoke-WebRequest ($ConsulUrl.AbsoluteUri.TrimEnd('/')+'/v1/snapshot') -Headers $headers -OutFile (Join-Path $dest 'consul.snap') -TimeoutSec 30 }
$files=@(Get-ChildItem -LiteralPath $dest -File | ForEach-Object { @{file=$_.Name; sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()} })
@{schema_version=1; observed_at=[DateTime]::UtcNow.ToString('o'); namespace=$Namespace; consul_index=@($response.Headers['X-Consul-Index'])[0]; confirmations=$receipts.Count; files=$files} |
    ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $dest 'export-manifest.json') -Encoding utf8
"Exported $($receipts.Count) confirmations: $dest"
