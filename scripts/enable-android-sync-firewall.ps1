#Requires -RunAsAdministrator
$ErrorActionPreference = 'Stop'
$ruleName = 'MusicPlayer-AndroidSync-Development'
$repository = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$program = [System.IO.Path]::GetFullPath((Join-Path $repository 'node_modules\electron\dist\electron.exe'))
if (-not (Test-Path -LiteralPath $program -PathType Leaf)) {
    throw 'Electron executable not found. Run npm install in the MusicPlayer repository first.'
}
if (Get-NetFirewallRule -Name $ruleName -ErrorAction SilentlyContinue) {
    Write-Output 'The development rule already exists. No firewall settings were changed.'
    return
}
New-NetFirewallRule -Name $ruleName -DisplayName 'Music Player Android sync (development)' `
    -Direction Inbound -Action Allow -Enabled True -Profile Private `
    -Program $program -Protocol TCP -LocalPort 40443 -RemoteAddress LocalSubnet | Out-Null
Write-Output 'Allowed only this Electron executable, private networks, local subnet, TCP 40443.'
Write-Output "To undo in an administrator PowerShell: Remove-NetFirewallRule -Name '$ruleName'"
