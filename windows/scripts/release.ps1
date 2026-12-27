<#
.SYNOPSIS
  Builds artifacts\EcoLink-<version>-win-x64.exe, which runs without installing anything. It is not signed.
#>
$ErrorActionPreference = 'Stop'
$windows = Split-Path $PSScriptRoot -Parent
$root = Split-Path $windows -Parent
$out = Join-Path $root 'artifacts\exe'
# Keeps the name of the Windows user out of the file.
$env:RUSTFLAGS = "--remap-path-prefix=$env:USERPROFILE=~"
$env:CL = "/d1trimfile:$env:USERPROFILE\"
dotnet publish (Join-Path $windows 'EcoLink.Windows\EcoLink.Windows.csproj') -c Release -nologo -v:m -p:SingleExe=true -o $out
if ($LASTEXITCODE) { throw 'The program could not be built.' }
$version = ([xml](Get-Content (Join-Path $windows 'Directory.Build.props'))).SelectSingleNode('//Version').InnerText
$exe = Join-Path $root "artifacts\EcoLink-$version-win-x64.exe"
Copy-Item (Join-Path $out 'EcoLink.exe') $exe -Force
Get-FileHash $exe -Algorithm SHA256 | Select-Object Hash, @{ n = 'MB'; e = { [math]::Round((Get-Item $exe).Length / 1MB, 1) } }, Path
