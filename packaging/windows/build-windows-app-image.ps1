$ErrorActionPreference = "Stop"

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\\..")).Path
Set-Location $projectRoot

$jarPath = Join-Path $projectRoot "target\\BCLauncher-1.0-SNAPSHOT.jar"
$iconPath = Join-Path $projectRoot "packaging\\windows\\bclauncher.ico"
$destRoot = Join-Path $projectRoot "dist\\windows"
$destPath = Join-Path $destRoot "app-image"
$inputPath = Join-Path $projectRoot "target\jpackage-input"

if (-not $env:JAVA_HOME) {
    throw "JAVA_HOME не задан. Установи JDK 21 и пропиши JAVA_HOME."
}

$jpackagePath = Join-Path $env:JAVA_HOME "bin\\jpackage.exe"
if (-not (Test-Path $jpackagePath)) {
    throw "Не найден jpackage.exe в $env:JAVA_HOME\\bin. Нужен именно JDK 21."
}

# Rebuild so that the packaged resources reflect this checkout.
& mvn -q -DskipTests clean package
if ($LASTEXITCODE -ne 0) {
    throw "Сборка Maven завершилась ошибкой."
}

New-Item -ItemType Directory -Force -Path $destRoot | Out-Null
New-Item -ItemType Directory -Force -Path $inputPath | Out-Null
Copy-Item -LiteralPath $jarPath -Destination $inputPath -Force
if (Test-Path $destPath) {
    Remove-Item -Recurse -Force $destPath
}

$jpackageArgs = @(
    "--type", "app-image",
    "--name", "BCLauncher",
    "--input", $inputPath,
    "--main-jar", "BCLauncher-1.0-SNAPSHOT.jar",
    "--main-class", "ru.minelab.launcher.BCLauncher",
    "--dest", $destPath,
    "--vendor", "BestCraft",
    "--app-version", "1.0.0",
    "--java-options", "-Dfile.encoding=UTF-8"
)
if (Test-Path $iconPath) {
    $jpackageArgs += @("--icon", $iconPath)
}

& $jpackagePath @jpackageArgs

if ($LASTEXITCODE -ne 0) {
    throw "jpackage завершился с ошибкой."
}

$exePath = Join-Path $destPath "BCLauncher\\BCLauncher.exe"
Write-Host ""
Write-Host "Готово. EXE находится здесь:" -ForegroundColor Green
Write-Host $exePath -ForegroundColor Green
