$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    & ./gradlew.bat --console=plain :app:assembleDebug
    if ($LASTEXITCODE) { throw 'APK assembly failed.' }
    New-Item -ItemType Directory -Force dist | Out-Null
    Copy-Item -LiteralPath 'app/build/outputs/apk/debug/app-debug.apk' -Destination 'dist/SirKnote.apk'
    Write-Output (Resolve-Path 'dist/SirKnote.apk').Path
} finally { Pop-Location }
