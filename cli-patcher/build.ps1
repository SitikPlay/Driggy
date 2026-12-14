param(
    [Parameter(Mandatory = $true)]
    [string]$Apk,

    [string]$Out = "build\driggy.apk",

    [string[]]$Patches = @(),

    [switch]$AllowMissing
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not (Get-Command javac -ErrorAction SilentlyContinue)) {
    Write-Error "Не найден javac. Установи JDK 17+ (например: winget install EclipseAdoptium.Temurin.21.JDK) и перезапусти PowerShell."
}

$pyCmd = $null
if (Get-Command python -ErrorAction SilentlyContinue) {
    $pyCmd = "python"
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
    $pyCmd = "py"
} else {
    Write-Error "Не найден Python 3. Установи Python 3.11+ (например: winget install Python.Python.3.12) и перезапусти PowerShell."
}

$argsList = @("-m", "patcher", $Apk, "-o", $Out)
if ($Patches.Count -gt 0) {
    $argsList += "--patches"
    $argsList += $Patches
}
if ($AllowMissing) {
    $argsList += "--allow-missing"
}

Write-Host "Запуск патчера Driggy..." -ForegroundColor Cyan
& $pyCmd @argsList
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}
