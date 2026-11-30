param(
    [string]$Destination = 'target/tencent-bundle'
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$bundleRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot $Destination))
$allowedRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot 'target')) + [IO.Path]::DirectorySeparatorChar
if (-not $bundleRoot.StartsWith($allowedRoot, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Bundle destination must be inside this project target directory.'
}
$jarPath = Join-Path $projectRoot 'target/cloud/InfiniteChat-Agent-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Run mvn -Pcloud package first.' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$jar = [IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    $forbidden = @($jar.Entries | Where-Object {
        $_.FullName -match '^BOOT-INF/classes/application[^/]*\.(yaml|yml|properties)$' -or
        $_.FullName -like 'BOOT-INF/classes/docs/*'
    })
    if ($forbidden.Count -gt 0) { throw 'Cloud JAR contains local configuration or knowledge documents; refusing to bundle.' }
} finally { $jar.Dispose() }
New-Item -ItemType Directory -Force -Path $bundleRoot, (Join-Path $bundleRoot 'build/filesystem-mcp'), (Join-Path $bundleRoot 'config') | Out-Null
foreach ($name in @('compose.yaml', 'Caddyfile', 'postgres-init.sql')) {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $name) -Destination (Join-Path $bundleRoot $name) -Force
}
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'config/application.properties') -Destination (Join-Path $bundleRoot 'config/application.properties') -Force
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'Dockerfile') -Destination (Join-Path $bundleRoot 'build/Dockerfile') -Force
Copy-Item -LiteralPath $jarPath -Destination (Join-Path $bundleRoot 'build/app.jar') -Force
foreach ($name in @('package.json','package-lock.json')) {
    Copy-Item -LiteralPath (Join-Path $projectRoot "runtime/filesystem-mcp/$name") -Destination (Join-Path $bundleRoot "build/filesystem-mcp/$name") -Force
}
Write-Output "Prepared cloud bundle at $bundleRoot (no local configuration, credentials or user documents copied)."
