<#
.SYNOPSIS
Fetches the exact Chiaki-NG / libcurl / dependency sources used by Remote Play
and applies the Artemis patches.

.DESCRIPTION
Chiaki-NG is AGPL-3.0-only (with the OpenSSL exception). See
third-party/chiaki-ng/README.md and LICENSES/README.md. This script only uses
git and network access to the upstream public repositories; the pinned
revisions are the corresponding source for the shipped ABI binaries.

.PARAMETER Dest
Directory to create the chiaki-ng and chiaki-deps checkouts in.

.PARAMETER ApplyPatches
Apply third-party/chiaki-ng/patches/*.patch after checkout (default: true).
#>
param(
    [Parameter(Mandatory = $true)][string]$Dest,
    [switch]$NoPatches
)

$ErrorActionPreference = 'Stop'
$ChiakiUrl = 'https://github.com/chiaki-ng/chiaki-ng.git'
$ChiakiCommit = '75b46121e5dc667fad7de253c823a439a94b1316'
$CurlCommit = '75a2079d5c28debb2eaa848ca9430f1fe0d7844c'
$JsonCUrl = 'https://github.com/json-c/json-c.git'
$JsonCCommit = 'b4c371fa0cbc4dcbaccc359ce9e957a22988fb34'
$MiniupnpUrl = 'https://github.com/miniupnp/miniupnp.git'
$MiniupnpCommit = 'b55145ec095652289a59c33603f3abafee898273'

function Invoke-Git([string]$Repository, [string[]]$Arguments) {
    git -C $Repository @Arguments
    if ($LASTEXITCODE -ne 0) { throw "git -C $Repository $($Arguments -join ' ') failed ($LASTEXITCODE)" }
}

$Dest = [System.IO.Path]::GetFullPath($Dest)
New-Item -ItemType Directory -Force -Path $Dest | Out-Null
$chiaki = Join-Path $Dest 'chiaki-ng'
$deps = Join-Path $Dest 'chiaki-deps'

if (-not (Test-Path (Join-Path $chiaki '.git'))) {
    git clone $ChiakiUrl $chiaki
    if ($LASTEXITCODE -ne 0) { throw 'git clone chiaki-ng failed' }
} else {
    Write-Host "Using existing checkout $chiaki"
}
Invoke-Git $chiaki @('fetch', 'origin', $ChiakiCommit)
Invoke-Git $chiaki @('checkout', '--detach', $ChiakiCommit)
Invoke-Git $chiaki @('submodule', 'update', '--init', '--recursive', 'third-party/curl', 'third-party/gf-complete', 'third-party/jerasure', 'third-party/nanopb')
$curl = Join-Path $chiaki 'third-party/curl'
Invoke-Git $curl @('checkout', '--detach', $CurlCommit)

New-Item -ItemType Directory -Force -Path $deps | Out-Null
if (-not (Test-Path (Join-Path $deps 'json-c/.git'))) {
    git clone $JsonCUrl (Join-Path $deps 'json-c')
    if ($LASTEXITCODE -ne 0) { throw 'git clone json-c failed' }
}
$jsonc = Join-Path $deps 'json-c'
Invoke-Git $jsonc @('fetch', 'origin', $JsonCCommit)
Invoke-Git $jsonc @('checkout', '--detach', $JsonCCommit)
if (-not (Test-Path (Join-Path $deps 'miniupnp/.git'))) {
    git clone $MiniupnpUrl (Join-Path $deps 'miniupnp')
    if ($LASTEXITCODE -ne 0) { throw 'git clone miniupnp failed' }
}
$miniupnp = Join-Path $deps 'miniupnp'
Invoke-Git $miniupnp @('fetch', 'origin', $MiniupnpCommit)
Invoke-Git $miniupnp @('checkout', '--detach', $MiniupnpCommit)

if (-not $NoPatches) {
    $patches = Join-Path $PSScriptRoot 'patches'
    Invoke-Git $chiaki @('apply', '--verbose', (Join-Path $patches 'chiaki-ng-artemis-android.patch'))
    Invoke-Git $curl @('apply', '--verbose', (Join-Path $patches 'curl-artemis-android.patch'))
}

Write-Host ''
Write-Host "Chiaki-NG sources ready under $Dest"
Write-Host "  -PCHIAKI_ROOT=$($chiaki -replace '\\','/') -PCHIAKI_DEPS_ROOT=$($deps -replace '\\','/')"
