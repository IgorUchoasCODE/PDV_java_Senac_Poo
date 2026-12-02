# ==============================================================================
# INICIALIZADOR DA INTERFACE WEB ACESSIVEL SAZONALISEI (HTML + CSS + JS)
# Compila incrementalmente via javac (target/cp.txt) e inicia na porta 8080
# ==============================================================================

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

if (-not (Test-Path "target\cp.txt")) {
    Write-Host "Gerando classpath com Maven..." -ForegroundColor Yellow
    mvn dependency:build-classpath -Dmdep.outputFile=target/cp.txt
}

$cpRaw = (Get-Content "target\cp.txt" -Raw).Trim()
$cp = $cpRaw -replace 'C:\\Users\\[^\\]+\\.m2\\repository', "$env:USERPROFILE\.m2\repository"

New-Item -ItemType Directory -Force -Path "target\classes" | Out-Null
Copy-Item -Path "src\main\resources\*" -Destination "target\classes" -Recurse -Force

$fontes = Get-ChildItem -Path "src\main\java" -Recurse -Filter "*.java" |
    Where-Object { $_.FullName -notlike "*\view\javafx\*" } |
    ForEach-Object { $_.FullName }

$argFile = "target\sources_web.txt"
$fontes | Set-Content -Path $argFile -Encoding UTF8

Write-Host "Compilando nucleo e servidor Web Sazonalisei..." -ForegroundColor Cyan
javac -encoding UTF-8 -cp "$cp;target\classes" -d "target\classes" "@$argFile"
if ($LASTEXITCODE -ne 0) {
    throw "Falha na compilacao Java."
}

$porta = if ($args.Count -gt 0) { $args[0] } else { "8080" }
Write-Host "Iniciando Sazonalisei Web em http://localhost:$porta ..." -ForegroundColor Green
java -Dfile.encoding=UTF-8 -cp "$cp;target\classes" br.com.senac.view.web.SazonaliseiWebServer $porta
