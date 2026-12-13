param([Parameter(Mandatory=$true)][string]$Destination)
$ErrorActionPreference = 'Stop'

# Windows exposes the phone through Explorer's portable-device namespace.
$shell = New-Object -ComObject Shell.Application
$folder = $shell.NameSpace(17)
foreach ($name in 'Galaxy A54 5G', 'Internal storage', 'Download', 'FM', 'logs', 'LTF') {
    $item = $folder.Items() | Where-Object { $_.IsFolder -and $_.Name -eq $name } | Select-Object -First 1
    if (!$item) {
        if ($name -in 'Galaxy A54 5G', 'Internal storage') {
            throw 'Connect and unlock the Galaxy A54 5G, select File transfer, then try again.'
        }
        throw "Cannot find '$name' on the phone. Expected Internal storage\Download\FM\logs\LTF."
    }
    $folder = $item.GetFolder
}

$logs = foreach ($item in $folder.Items()) {
    if ($item.IsFolder) { continue }
    $name = $item.ExtendedProperty('System.FileName')
    if (!$name) { $name = $item.Name }
    if ($name -notmatch '^LTF-[^\\/]+\.jsonl$') { continue }
    $modified = $item.ExtendedProperty('System.DateModified')
    if (!$modified) { $modified = $item.ModifyDate }
    if (!$modified -or ([datetime]$modified).Year -lt 2000) {
        throw "Windows did not report a modification time for $name. Reconnect the phone and try again."
    }
    [pscustomobject]@{ Item = $item; Name = $name; Modified = [datetime]$modified }
}
$latest = $logs | Sort-Object Modified, Name -Descending | Select-Object -First 1
if (!$latest) { throw 'No LTF-*.jsonl files found in Download\FM\logs\LTF on the Galaxy A54 5G.' }

$path = Join-Path $Destination $latest.Name
$expected = $latest.Item.ExtendedProperty('System.Size')
if ($null -eq $expected) { throw "Windows could not read the size of $($latest.Name). Try again after the run finishes." }
$shell.NameSpace($Destination).CopyHere($latest.Item, 1044)
$deadline = [DateTime]::UtcNow.AddMinutes(2)
do {
    Start-Sleep -Milliseconds 200
    $localFile = Get-Item -LiteralPath $path -ErrorAction SilentlyContinue
    if ($localFile -and $localFile.Length -ge [long]$expected) {
        # Confirm Explorer has released the local copy before the report reads it.
        try {
            $stream = [IO.File]::Open($path, 'Open', 'Read', 'None')
            $stream.Dispose()
            return
        } catch [IO.IOException] { }
    }
} while ([DateTime]::UtcNow -lt $deadline)
throw "Copying $($latest.Name) did not finish. Check the USB connection and try again."
