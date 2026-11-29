# Builds the patches and patches the stock NetMirror APK.
# Usage: pwsh build.ps1 -Out netmirror-save-v2 [-Test]   (-Test adds the debug "Export test hook" patch)
param([Parameter(Mandatory = $true)][string]$Out, [switch]$Test)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.12.101-hotspot'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:GITHUB_ACTOR = 'local'; $env:GITHUB_TOKEN = 'local-dummy'   # dummy: the vendored jars need no token
Push-Location $root
& .\gradlew.bat --no-daemon -q -I local-maven-first.init.gradle :patches:build "-Dorg.gradle.jvmargs=-Xmx1100m" 2>&1 |
    Select-String -Pattern 'error|FAILED|e: ' | Select-Object -First 20
$pw = ((Get-Content out\KEY-DO-NOT-DELETE.txt) | Where-Object { $_ -match '^storepass=' }) -replace 'storepass=', ''
$extra = @()
if ($Test) { $extra = @('-e', 'Export test hook') }
& java -jar C:\Users\ygutt\Desktop\Projects\gvoice-apk\tools\morphe-desktop-2.1.1-all.jar patch -p patches\build\libs\patches-1.0.0.mpp `
    -o "out\$Out.apk" "--keystore=out\netmirror.keystore" --keystore-entry-alias=nm "--keystore-password=$pw" "--keystore-entry-password=$pw" `
    @extra apk\NetMirror-V3.1.apk 2>&1 | Select-String -Pattern 'Applied|ERROR|Saved to|Executing|FAIL'
Pop-Location
