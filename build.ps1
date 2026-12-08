$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    & ./gradlew.bat --console=plain :app:assembleRelease
    if ($LASTEXITCODE) { throw 'APK assembly failed.' }
    New-Item -ItemType Directory -Force dist | Out-Null
    Copy-Item -LiteralPath 'app/build/outputs/apk/release/app-release.apk' -Destination 'dist/SirKnote.apk'
    Write-Output (Resolve-Path 'dist/SirKnote.apk').Path
} finally { Pop-Location }
