param([string] $Source)

$ErrorActionPreference = 'Stop'
if (!$Source) {
    $Source = if (Test-Path -LiteralPath (Join-Path $PSScriptRoot 'Dictor.exe')) {
        $PSScriptRoot
    } else {
        Join-Path $PSScriptRoot 'build\windows\bundle\Dictor'
    }
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if (!(Test-Path -LiteralPath (Join-Path $Source 'Dictor.exe') -PathType Leaf) -or
    !(Test-Path -LiteralPath (Join-Path $Source '_internal') -PathType Container)) {
    throw "Dictor.exe and its runtime must be in the source folder: $Source"
}

$programs = (New-Item -ItemType Directory -Path (Join-Path $env:LOCALAPPDATA 'Programs') -Force).FullName
$destination = Join-Path $programs 'Dictor'
$executable = Join-Path $destination 'Dictor.exe'

if ($Source -ne $destination) {
    if (Get-Process -Name Dictor -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $executable }) {
        throw 'Close the installed Dictor before updating it.'
    }

    $operationId = [guid]::NewGuid().ToString('N')
    $stage = [IO.Path]::GetFullPath((Join-Path $programs ".Dictor-stage-$operationId"))
    $backup = [IO.Path]::GetFullPath((Join-Path $programs ".Dictor-previous-$operationId"))
    foreach ($path in $destination, $stage, $backup) {
        if ([IO.Path]::GetDirectoryName($path) -ne $programs) {
            throw "Invalid installation path: $path"
        }
    }
    try {
        New-Item -ItemType Directory -Path $stage | Out-Null
        Get-ChildItem -LiteralPath $Source -Force | ForEach-Object {
            Copy-Item -LiteralPath $_.FullName -Destination $stage -Recurse
        }
        if (Test-Path -LiteralPath $destination) {
            [IO.Directory]::Move($destination, $backup)
        }
        [IO.Directory]::Move($stage, $destination)
    } finally {
        if (Test-Path -LiteralPath $stage) {
            Remove-Item -LiteralPath $stage -Recurse -Force
        }
        if (Test-Path -LiteralPath $backup) {
            if (Test-Path -LiteralPath $destination) {
                Remove-Item -LiteralPath $backup -Recurse -Force
            } else {
                [IO.Directory]::Move($backup, $destination)
            }
        }
    }
}

$wsh = New-Object -ComObject WScript.Shell
$linkPath = Join-Path ([Environment]::GetFolderPath('Programs')) 'Dictor.lnk'
$shortcut = $wsh.CreateShortcut($linkPath)
$shortcut.TargetPath = $executable
$shortcut.WorkingDirectory = $destination
$icon = Join-Path $destination '_internal\windows\assets\dictor.ico'
$shortcut.IconLocation = if (Test-Path -LiteralPath $icon) { "$icon,0" } else { "$executable,0" }
$shortcut.Description = 'Dictor'
$shortcut.Save()
Get-Item -LiteralPath $linkPath | Select-Object Name, FullName
