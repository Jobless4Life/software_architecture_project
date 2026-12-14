# Stops the database and LDAP containers. Close the service windows yourself.
$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

foreach ($service in @("auth-service", "candidate-service", "application-service")) {
    Push-Location (Join-Path $Root $service)
    try {
        docker compose stop
    } finally {
        Pop-Location
    }
}

Write-Host "Infrastructure stopped. Close the PowerShell windows that are running the services and the web client."
