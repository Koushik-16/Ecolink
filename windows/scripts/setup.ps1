<#
.SYNOPSIS
  Fetches the project-local build tools into .tools in the main folder (nothing is installed system-wide).
.DESCRIPTION
  Perl     - portable Strawberry Perl. OpenSSL's build (used by SQLCipher) needs a native Windows Perl.
  Bindgen  - uniffi-bindgen-cs, which generates the C# bindings for the Rust core.
#>
param([ValidateSet('All', 'Perl', 'Bindgen')][string]$Part = 'All')

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$tools = Join-Path (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent) '.tools'
New-Item -ItemType Directory -Force $tools | Out-Null

$perlUrl = 'https://github.com/StrawberryPerl/Perl-Dist-Strawberry/releases/download/SP_54232_64bit/strawberry-perl-5.42.3.2-64bit-portable.zip'
$perlSha = '102f1c85d0b12e3e03931e07bf755a12d556726fac2f1a5f18f64f09f74f1cca'
$bindgenTag = 'v0.12.1+v0.32.2'   # must match the uniffi version in core/Cargo.toml

if ($Part -in 'All', 'Perl') {
    $perl = Join-Path $tools 'strawberry-perl'
    if (Test-Path (Join-Path $perl 'perl\bin\perl.exe')) { 'Perl: already present' }
    else {
        $zip = Join-Path $tools 'strawberry-perl.zip'
        'Perl: downloading (about 290 MB)...'
        & curl.exe -sSL --fail --retry 3 -o $zip $perlUrl
        if ($LASTEXITCODE) { throw 'Perl download failed.' }
        if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $perlSha) {
            Remove-Item $zip -Force
            throw 'Perl download does not match the pinned SHA-256.'
        }
        New-Item -ItemType Directory -Force $perl | Out-Null
        # Only Perl itself is needed, not the bundled GCC toolchain.
        & "$env:SystemRoot\System32\tar.exe" -xf $zip -C $perl 'perl'
        if ($LASTEXITCODE) { throw 'Perl extraction failed.' }
        Remove-Item $zip -Force
        'Perl: ready'
    }
}

if ($Part -in 'All', 'Bindgen') {
    if (Test-Path (Join-Path $tools 'bin\uniffi-bindgen-cs.exe')) { 'uniffi-bindgen-cs: already present' }
    else {
        & cargo install uniffi-bindgen-cs --git https://github.com/NordSecurity/uniffi-bindgen-cs --tag $bindgenTag --root $tools --locked
        if ($LASTEXITCODE) { throw 'uniffi-bindgen-cs install failed.' }
        'uniffi-bindgen-cs: ready'
    }
}
