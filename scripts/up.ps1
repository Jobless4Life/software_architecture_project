# Starts databases, LDAP, the three services, and the web client.
$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

Write-Host "Starting MySQL and OpenLDAP..."
foreach ($service in @("auth-service", "candidate-service", "application-service")) {
    Push-Location (Join-Path $Root $service)
    try {
        docker compose up -d
        if ($LASTEXITCODE -ne 0) {
            throw "docker compose failed in $service"
        }
    } finally {
        Pop-Location
    }
}

$containers = @(
    "recruitment-auth-db",
    "recruitment-openldap",
    "recruitment-candidate-db",
    "recruitment-application-db"
)
$deadline = (Get-Date).AddMinutes(3)
foreach ($name in $containers) {
    while ($true) {
        $status = docker inspect --format "{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}" $name 2>$null
        if ($status -eq "healthy") {
            Write-Host "$name is healthy"
            break
        }
        if ((Get-Date) -gt $deadline) {
            throw "$name did not become healthy (last status: $status)"
        }
        Start-Sleep -Seconds 2
    }
}

function Start-Window($directory, $command) {
    Start-Process -FilePath "powershell.exe" -WorkingDirectory $directory -ArgumentList @(
        "-NoExit",
        "-Command",
        $command
    ) | Out-Null
}

Write-Host "Starting auth-service, candidate-service, and application-service..."
Start-Window (Join-Path $Root "auth-service") ".\mvnw.cmd spring-boot:run"
Start-Sleep -Seconds 2
Start-Window (Join-Path $Root "candidate-service") ".\mvnw.cmd spring-boot:run"
Start-Sleep -Seconds 2
Start-Window (Join-Path $Root "application-service") ".\mvnw.cmd spring-boot:run"

$frontend = Join-Path $Root "frontend"
if (-not (Test-Path (Join-Path $frontend "node_modules"))) {
    Write-Host "Installing frontend dependencies..."
    Push-Location $frontend
    try {
        npm install
        if ($LASTEXITCODE -ne 0) {
            throw "npm install failed"
        }
    } finally {
        Pop-Location
    }
}

Write-Host "Starting the web client..."
Start-Window $frontend "npm run dev"

Write-Host ""
Write-Host "Open http://localhost:5173 once the four windows are up."
Write-Host "Demo password for every seeded account: password123"
Write-Host "  admin@company.com  hr@company.com  interviewer@company.com  ldap.hr@company.com"
