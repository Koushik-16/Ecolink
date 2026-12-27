<#
.SYNOPSIS
  Builds artifacts\EcoLink-<version>-win-<x64|arm64>.exe, which runs without installing anything. It is not signed.
.DESCRIPTION
  ARM64 on a PC with another processor needs the component "MSVC ARM64 build tools" of Visual Studio. Without it, build
  the core with linux/scripts/windows-arm64-core.sh (Linux or WSL) and give the finished file with -Core.
.PARAMETER Core
  A finished ecolink_core.dll for this platform.
#>
param([ValidateSet('x64', 'ARM64')][string]$Platform = 'x64', [string]$Core)
$ErrorActionPreference = 'Stop'
$windows = Split-Path $PSScriptRoot -Parent
$root = Split-Path $windows -Parent
$name = $Platform.ToLowerInvariant()
$out = Join-Path $root "artifacts\exe-$name"
# Keeps the name of the Windows user out of the file.
$env:RUSTFLAGS = "--remap-path-prefix=$env:USERPROFILE=~"
$env:CL = "/d1trimfile:$env:USERPROFILE\"
$options = @("-p:Platform=$Platform")
if ($Core) { $options += '-p:SkipRustBuild=true', "-p:RustDll=$(Resolve-Path $Core)" }
dotnet publish (Join-Path $windows 'EcoLink.Windows\EcoLink.Windows.csproj') -c Release -nologo -v:m -p:SingleExe=true $options -o $out
if ($LASTEXITCODE) { throw 'The program could not be built.' }
$version = ([xml](Get-Content (Join-Path $windows 'Directory.Build.props'))).SelectSingleNode('//Version').InnerText
$exe = Join-Path $root "artifacts\EcoLink-$version-win-$name.exe"
Copy-Item (Join-Path $out 'EcoLink.exe') $exe -Force
Get-FileHash $exe -Algorithm SHA256 | Select-Object Hash, @{ n = 'MB'; e = { [math]::Round((Get-Item $exe).Length / 1MB, 1) } }, Path
