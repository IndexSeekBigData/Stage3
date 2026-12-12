#requires -Version 7.0
param([Parameter(Mandatory)][string]$ManifestPath,[Parameter(Mandatory)][uri]$WorkerAdmin,
      [Parameter(Mandatory)][uri]$MirrorBase,[Parameter(Mandatory)][string]$LedgerPath,
      [ValidateSet('base','addition','all')][string]$Split='base',[ValidateRange(1,1200)][int]$Limit=1200)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
foreach($uri in @($WorkerAdmin,$MirrorBase)) { if($uri.Scheme -notin @('http','https') -or !$uri.IsAbsoluteUri -or $uri.UserInfo) { throw 'Expected absolute HTTP(S) URL without credentials' } }
$path=[IO.Path]::GetFullPath($LedgerPath); [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path)) | Out-Null
$manifestHash=(Get-FileHash -LiteralPath $ManifestPath -Algorithm SHA256).Hash.ToLowerInvariant()
# Append and flush one client submission receipt at a time; this is not a storage confirmation.
$stream=[IO.File]::Open($path,'Append','Write','Read'); $writer=[IO.StreamWriter]::new($stream,[Text.UTF8Encoding]::new($false))
try {
    $rows=@(Import-Csv -LiteralPath $ManifestPath | Where-Object { $Split -eq 'all' -or $_.split -eq $Split } | Select-Object -First $Limit)
    if(!$rows.Count) { throw 'No manifest rows matched' }
    foreach($row in $rows) {
        if($row.revision -notmatch '^[a-f0-9]{64}$' -or [int]$row.book_id -lt 1 -or [int]$row.book_id -gt 10000000) { throw 'Invalid manifest identity' }
        $source=$MirrorBase.AbsoluteUri.TrimEnd('/') + "/cache/epub/$($row.book_id)/pg$($row.book_id).txt"
        $body=@{book_id=[int]$row.book_id; revision=$row.revision; source_url=$source} | ConvertTo-Json -Compress
        $reply=Invoke-RestMethod ($WorkerAdmin.AbsoluteUri.TrimEnd('/')+'/internal/tasks') -Method Post -ContentType 'application/json' -Body $body -TimeoutSec 10
        $event=@{event='submission_accepted'; observed_at=[DateTime]::UtcNow.ToString('o'); task=$reply; manifest_sha256=$manifestHash}
        $writer.WriteLine(($event | ConvertTo-Json -Depth 10 -Compress)); $writer.Flush(); $stream.Flush($true)
    }
    "Submitted $($rows.Count) immutable document tasks; ledger: $path"
} finally { $writer.Dispose() }
