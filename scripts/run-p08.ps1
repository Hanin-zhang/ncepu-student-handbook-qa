$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $repoRoot '.env'

# Load root .env
if (Test-Path -LiteralPath $envFile) {
    foreach ($line in (Get-Content -LiteralPath $envFile -Encoding UTF8)) {
        $item = $line.Trim()
        if ($item.Length -eq 0 -or $item.StartsWith('#')) { continue }

        $pos = $item.IndexOf('=')
        if ($pos -lt 1) { continue }

        $key = $item.Substring(0, $pos).Trim()
        $value = $item.Substring($pos + 1).Trim()

        if ($value.Length -ge 2) {
            if (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'"))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
        }

        [Environment]::SetEnvironmentVariable($key, $value, 'Process')
    }
}

function New-DevSecret {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
    }
    finally {
        $rng.Dispose()
    }
    return [Convert]::ToBase64String($bytes)
}

function Read-PlainPassword([string]$Prompt) {
    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $ptr = [IntPtr]::Zero
    try {
        $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
    }
    finally {
        if ($ptr -ne [IntPtr]::Zero) {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
        }
    }
}

# Development configuration
if ([string]::IsNullOrWhiteSpace($env:HMAC_KEY_ID)) {
    $env:HMAC_KEY_ID = 'k1'
}
if ([string]::IsNullOrWhiteSpace($env:HMAC_SECRET)) {
    $env:HMAC_SECRET = New-DevSecret
}
if ([string]::IsNullOrWhiteSpace($env:JWT_SECRET)) {
    $env:JWT_SECRET = New-DevSecret
}
if ([string]::IsNullOrWhiteSpace($env:RAG_HOST)) {
    $env:RAG_HOST = '127.0.0.1'
}
if ([string]::IsNullOrWhiteSpace($env:RAG_PORT)) {
    $env:RAG_PORT = '50051'
}

$env:RAG_TLS_ENABLED = 'true'
$defaultCa = Join-Path $repoRoot 'java-service\src\test\resources\tls\test-ca.crt'

if ([string]::IsNullOrWhiteSpace($env:RAG_TLS_CA_PATH) -or
    !(Test-Path -LiteralPath $env:RAG_TLS_CA_PATH)) {
    $env:RAG_TLS_CA_PATH = $defaultCa
}

if (!(Test-Path -LiteralPath $env:RAG_TLS_CA_PATH)) {
    throw 'RAG TLS CA certificate file not found.'
}

if ([string]::IsNullOrWhiteSpace($env:CORS_ALLOWED_ORIGINS)) {
    $env:CORS_ALLOWED_ORIGINS = 'http://127.0.0.1:5173'
}

if ([string]::IsNullOrWhiteSpace($env:JAVA_DB_URL)) {
    $env:JAVA_DB_URL = 'jdbc:mysql://127.0.0.1:3306/student_rag?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false'
}
if ([string]::IsNullOrWhiteSpace($env:JAVA_DB_USER)) {
    $env:JAVA_DB_USER = 'rag_app'
}
if ([string]::IsNullOrWhiteSpace($env:JAVA_DB_PASSWORD)) {
    $env:JAVA_DB_PASSWORD = Read-PlainPassword 'Enter JAVA_DB_PASSWORD'
}

if ([string]::IsNullOrWhiteSpace($env:P08_ADMIN_USERNAME)) {
    $env:P08_ADMIN_USERNAME = Read-Host 'Enter first administrator username'
}
if ([string]::IsNullOrWhiteSpace($env:P08_ADMIN_PASSWORD)) {
    $env:P08_ADMIN_PASSWORD = Read-PlainPassword 'Set first administrator password'
}

if ([string]::IsNullOrWhiteSpace($env:P08_ADMIN_USERNAME) -or
    [string]::IsNullOrWhiteSpace($env:P08_ADMIN_PASSWORD)) {
    throw 'Administrator username and password are required.'
}

# Locate Maven
if (!(Get-Command mvn -ErrorAction SilentlyContinue)) {
    $mavenBin = 'F:\Tools\apache-maven-3.10.2\bin'
    if (Test-Path (Join-Path $mavenBin 'mvn.cmd')) {
        $env:Path = "$mavenBin;$env:Path"
    }
}

if (!(Get-Command mvn -ErrorAction SilentlyContinue)) {
    throw 'Maven not found. Check Maven PATH.'
}

Write-Host ''
Write-Host '========== P08 Java Service ==========' -ForegroundColor Green
Write-Host 'Configuration loaded.'
Write-Host 'Starting Maven...'

Push-Location (Join-Path $repoRoot 'java-service')
try {
    mvn spring-boot:run
    $result = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($result -ne 0) {
    throw "Maven exited with code $result"
}
