<#
.SYNOPSIS
  Builds the package for the Microsoft Store into artifacts\ (not signed: the Store does that).
#>
$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$out = Join-Path $root 'artifacts\'
dotnet build (Join-Path $root 'windows\EcoLink.Windows\EcoLink.Windows.csproj') -c Release -nologo -v:m `
    -p:StorePackage=true "-p:AppxPackageDir=$out"
if ($LASTEXITCODE) { throw 'The package could not be built.' }
Get-ChildItem $out -Recurse -Include *.msix, *.msixupload | Select-Object FullName, Length
