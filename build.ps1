# Builds the plugin inside Docker and exports the results to ./out:
#   out/distributions/*.zip - the plugin, out/reports - test and verifier reports.
# Publishing an update to JetBrains Marketplace (after the first, manual upload):
#   $env:PUBLISH_TOKEN = '<token>'; ./build.ps1 -Tasks 'check buildPlugin publishPlugin' -NoCache
param(
    [string]$Tasks = 'check buildPlugin verifyPluginStructure',
    # Docker context to build on; empty means the current one.
    [string]$Context = '',
    [switch]$NoCache
)

$ErrorActionPreference = 'Stop'
$out = Join-Path $PSScriptRoot 'out'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }

$dockerArgs = @()
if ($Context) { $dockerArgs += @('--context', $Context) }
$dockerArgs += @(
    'build',
    '--target', 'dist',
    '--build-arg', "GRADLE_TASKS=$Tasks",
    '--output', "type=local,dest=$out",
    '--progress', 'plain'
)
# The token is handed over as a BuildKit secret, read from the environment of this script.
if ($env:PUBLISH_TOKEN) { $dockerArgs += @('--secret', 'id=publish_token,env=PUBLISH_TOKEN') }
if ($NoCache) { $dockerArgs += '--no-cache' }
$dockerArgs += $PSScriptRoot

& docker @dockerArgs
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$code = [int](Get-Content (Join-Path $out 'exit-code') -Raw).Trim()
if ($code -ne 0) {
    Write-Host "Gradle failed with exit code $code; reports are in $out\reports"
    exit $code
}
Get-ChildItem (Join-Path $out 'distributions') -Filter *.zip | ForEach-Object { Write-Host "Built $($_.FullName)" }
