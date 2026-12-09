#requires -Version 5.1
[CmdletBinding()]
param(
    [string]$WorkerName = "online-challenges-sync",
    [string]$RepositoryOwner = "RomanLyavin",
    [string]$RepositoryName = "online-challenges",
    [string]$Branch = "main",
    [string]$WorkerUrl = "https://online-challenges-sync.trackfix-bug-report.workers.dev"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

[Console]::OutputEncoding = [Text.Encoding]::UTF8
[Console]::InputEncoding = [Text.Encoding]::UTF8
$OutputEncoding = [Text.Encoding]::UTF8

$ScriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptRoot
$WorkerDirectory = Join-Path (Join-Path $RepoRoot "worker") "sync"
$WorkerName = if ([string]::IsNullOrWhiteSpace($WorkerName)) { "online-challenges-sync" } else { $WorkerName.Trim() }
$WorkerUrl = $WorkerUrl.Trim().TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($WorkerUrl)) {
    throw "Нужен адрес Worker (`WorkerUrl`)."
}

function Write-Step([string]$Text) {
    Write-Host ""
    Write-Host "== $Text ==" -ForegroundColor Cyan
}

function Write-Ok([string]$Text) {
    Write-Host "OK: $Text" -ForegroundColor Green
}

function Read-WithDefault([string]$Prompt, [string]$DefaultValue = "") {
    $answer = Read-Host -Prompt $Prompt
    if ([string]::IsNullOrWhiteSpace($answer)) { return $DefaultValue }
    return $answer.Trim()
}

function Read-Confirm([string]$Prompt, [bool]$DefaultValue = $true) {
    $suffix = if ($DefaultValue) { "[Y/n]" } else { "[y/N]" }
    $answer = Read-Host -Prompt "$Prompt $suffix"
    if ([string]::IsNullOrWhiteSpace($answer)) { return $DefaultValue }
    return $answer -match '^(?i)(y|yes|д|да)$'
}

function Read-SecretValue([string]$Prompt) {
    $value = Read-Host -Prompt $Prompt -AsSecureString
    if ($value.Length -eq 0) { throw "Пустое значение секрета: $Prompt" }
    return $value
}

function ConvertFrom-SecureStringPlain([Security.SecureString]$SecureValue) {
    if ($null -eq $SecureValue -or $SecureValue.Length -eq 0) { return "" }
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecureValue)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

function Test-CommandAvailable([string]$Name) {
    return $null -ne (Get-Command $Name -ErrorAction SilentlyContinue)
}

function Test-CloudflareTokenVerify([string]$VerifyUri, [string]$ApiToken, [string]$SourceName) {
    try {
        $response = Invoke-RestMethod `
            -Uri $VerifyUri `
            -Method Get `
            -Headers @{ 'Authorization' = "Bearer $ApiToken" } `
            -TimeoutSec 30

        $status = ""
        if ($null -ne $response.result -and $response.result.PSObject.Properties.Name -contains 'status') {
            $status = [string]$response.result.status
        }

        if ($response.success -eq $true -and $status -eq 'active') {
            Write-Ok "Cloudflare API token active ($SourceName verify); значение не печатается"
            return $true
        }

        Write-Host "Cloudflare token verify ($SourceName): success=$($response.success) status=$status" -ForegroundColor Yellow
        return $false
    } catch {
        $code = 0
        $message = ''
        try {
            if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
                $errorJson = $_.ErrorDetails.Message | ConvertFrom-Json
                if ($null -ne $errorJson.errors -and @($errorJson.errors).Count -gt 0) {
                    $firstError = @($errorJson.errors)[0]
                    if ($firstError.PSObject.Properties.Name -contains 'code' -and $firstError.code) { $code = [int]$firstError.code }
                    if ($firstError.PSObject.Properties.Name -contains 'message' -and $firstError.message) { $message = [string]$firstError.message }
                }
            }
        } catch { }

        Write-Host "Cloudflare token verify ($SourceName) failed: code=$code message=$message" -ForegroundColor Yellow
        return $false
    }
}

function Test-CloudflareApiToken([string]$ApiToken, [string]$AccountId) {
    $tokenValue = $ApiToken.Trim()
    if ($tokenValue.StartsWith('Bearer ')) { $tokenValue = $tokenValue.Substring(7).Trim() }

    if (Test-CloudflareTokenVerify 'https://api.cloudflare.com/client/v4/user/tokens/verify' $tokenValue 'user-owned') { return }

    if (-not [string]::IsNullOrWhiteSpace($AccountId)) {
        $encodedAccountId = [Uri]::EscapeDataString($AccountId.Trim())
        if (Test-CloudflareTokenVerify "https://api.cloudflare.com/client/v4/accounts/$encodedAccountId/tokens/verify" $tokenValue 'account-owned') { return }
    }

    Write-Host ""
    Write-Host "Что проверить:" -ForegroundColor Yellow
    Write-Host "1. Использовать Cloudflare API Token, а НЕ Global API Key."
    Write-Host "2. Token status = Active, срок действия не истёк, token не revoked."
    Write-Host "3. Вставить только сам token, без `Bearer`, кавычек, пробелов."
    Write-Host "4. Permissions: Workers Scripts → Edit; Account Settings → Read; User Details → Read."
    Write-Host "5. Account-scoped token требует правильный Cloudflare Account ID."
    Write-Host "6. `code: 9109 Invalid access token` обычно означает неверный/неактивный token, а не ошибку Worker."
    Write-Host "Создать новый token: Cloudflare → My Profile → API Tokens → Create Token → Edit Cloudflare Workers."
    throw "Cloudflare API token invalid / inactive / wrong type. Значение token не печатается."
}

function Invoke-Native([scriptblock]$Command, [string]$ErrorMessage) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw "$ErrorMessage (код $LASTEXITCODE). Значения секретов не выводились." }
}

function Invoke-Wrangler([string[]]$Arguments, [string]$ErrorMessage) {
    # Вывод `wrangler secret put/list`, ошибок и логов не должен содержать значения секретов.
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & npx wrangler @Arguments
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }
    if ($exitCode -ne 0) { throw "$ErrorMessage (код $exitCode). Значения секретов не выводились." }
}

function Put-CloudflareSecret([string]$Name, [string]$PlainValue) {
    if ([string]::IsNullOrWhiteSpace($PlainValue)) { throw "Секрет $Name пустой." }

    # `wrangler secret put NAME` читает значение из stdin; значение не попадает в аргументы команды.
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = $PlainValue | & npx wrangler secret put $Name
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }
    if ($exitCode -ne 0) {
        # Не печатаем `$output`, чтобы случайно не раскрыть значение.
        throw "Не удалось задать secret `$Name`. Ошибка Wrangler не печатается, чтобы не раскрыть секрет. Проверьте доступ Cloudflare и повторите."
    }
    Write-Ok "Secret `$Name задан"
}

function Get-WranglerSecretNames {
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = & npx wrangler secret list
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }
    if ($exitCode -ne 0) {
        throw "Не удалось получить список secrets. Ошибка Wrangler не печатается. Проверьте Cloudflare API token / Account ID."
    }

    $names = @()
    $jsonText = ($output | Out-String).Trim()
    if (-not [string]::IsNullOrWhiteSpace($jsonText)) {
        try {
            $parsed = $jsonText | ConvertFrom-Json
            foreach ($item in @($parsed)) {
                if ($null -ne $item -and $item.PSObject.Properties.Name -contains 'name' -and $item.name) {
                    $names += [string]$item.name
                }
            }
        } catch {
            # Если Wrangler вывел текст, ищем только известные имена; значения секретов не выводим.
            foreach ($known in @('SYNC_KEY', 'GITHUB_APP_ID', 'GITHUB_PRIVATE_KEY', 'GITHUB_INSTALLATION_ID', 'GITHUB_CLIENT_ID')) {
                if ($jsonText.Contains($known)) { $names += $known }
            }
        }
    }
    return @($names | Sort-Object -Unique)
}

function Ensure-Secret([string[]]$ExistingNames, [string]$Name, [string]$Prompt) {
    if ($ExistingNames -contains $Name) {
        if (Read-Confirm "$Name уже задан. Оставить текущее значение?" $true) {
            Write-Ok "$Name уже задан"
            return
        }
    }

    $secureValue = Read-SecretValue $Prompt
    $plainValue = ConvertFrom-SecureStringPlain $secureValue
    try {
        Put-CloudflareSecret $Name $plainValue
    } finally {
        $plainValue = $null
        $secureValue.Dispose()
    }
}

function Convert-GitHubPrivateKeyToPkcs8([string]$KeyPath) {
    if (-not (Test-CommandAvailable 'openssl')) {
        throw "Ключ имеет PKCS#1 (`BEGIN RSA PRIVATE KEY`). Нужен `openssl` для конвертации в PKCS#8, либо подайте PEM с `BEGIN PRIVATE KEY`."
    }

    $converted = & openssl pkcs8 -topk8 -nocrypt -in $KeyPath
    if ($LASTEXITCODE -ne 0) { throw "OpenSSL не смог конвертировать private key в PKCS#8. Значение ключа не печатается." }
    return ($converted -join "`n")
}

function Read-GitHubPrivateKeyPem {
    Write-Host ""
    Write-Host "Где взять GitHub App private key:" -ForegroundColor Yellow
    Write-Host "GitHub → Settings → Developer settings → GitHub Apps → ваша App → General → Private keys → Generate a private key."
    Write-Host "Сохраните .pem локально. Сам ключ не нужно вставлять в чат."

    $rawPath = Read-Host -Prompt "Путь к файлу private key (.pem), PKCS#8 или PKCS#1"
    if ([string]::IsNullOrWhiteSpace($rawPath)) { throw "Нужен путь к private key." }

    $keyPath = [IO.Path]::GetFullPath($rawPath.Trim().Trim('"'))
    if (-not (Test-Path -LiteralPath $keyPath -PathType Leaf)) { throw "Файл private key не найден." }

    $pem = [IO.File]::ReadAllText($keyPath)
    if ($pem.Contains('-----BEGIN PRIVATE KEY-----')) { return $pem.Trim() }
    if ($pem.Contains('-----BEGIN RSA PRIVATE KEY-----')) { return (Convert-GitHubPrivateKeyToPkcs8 $keyPath).Trim() }
    if ($pem.Contains('-----BEGIN ENCRYPTED PRIVATE KEY-----')) { throw "Нужен unencrypted private key." }
    if ($pem.Contains('-----BEGIN OPENSSH PRIVATE KEY-----')) { throw "Нужен PEM PKCS#1/PKCS#8, не OpenSSH private key." }

    throw "Не найден `BEGIN PRIVATE KEY` или `BEGIN RSA PRIVATE KEY`."
}

function Get-TomlSimpleValue([string]$Toml, [string]$Name) {
    $escapedName = [Regex]::Escape($Name)
    if ($Toml -match "(?m)^\s*$escapedName\s*=\s*`"([^`"]*)`"") { return $Matches[1] }
    return $null
}

function Get-HttpStatusCode([object]$ErrorRecord) {
    try {
        if ($ErrorRecord.Exception.Response -and $ErrorRecord.Exception.Response.StatusCode) {
            return [int]$ErrorRecord.Exception.Response.StatusCode
        }
    } catch { }
    return 0
}

function Check-WorkerHealth {
    Write-Step "Проверка GET /health"
    try {
        $response = Invoke-RestMethod -Uri "$WorkerUrl/health" -Method Get -TimeoutSec 30
        if ($response.ok -eq $true) {
            Write-Ok "GET /health отвечает"
        } else {
            Write-Host "GET /health ответил, но поле ok не true." -ForegroundColor Yellow
        }
    } catch {
        $status = Get-HttpStatusCode $_
        Write-Host "GET /health FAILED status=$status type=$($_.Exception.GetType().Name). Ошибка без секретов." -ForegroundColor Red
        throw
    }
}

function Check-WorkerFile([string]$SyncKey, [string]$Path) {
    $encodedPath = [Uri]::EscapeDataString($Path)
    $uri = "$WorkerUrl/v1/file?path=$encodedPath"
    $headers = @{ 'X-Sync-Key' = $SyncKey; 'Content-Type' = 'application/json; charset=utf-8' }

    Write-Step "Проверка GET /v1/file path=$Path"
    try {
        $response = Invoke-RestMethod -Uri $uri -Method Get -Headers $headers -TimeoutSec 30
        $hasContent = $false
        $shaPresent = $false
        if ($null -ne $response) {
            $properties = @($response.PSObject.Properties.Name)
            if ($properties -contains 'contentBase64') {
                $hasContent = -not [string]::IsNullOrWhiteSpace([string]$response.contentBase64)
            }
            if ($properties -contains 'sha') {
                $shaPresent = -not [string]::IsNullOrWhiteSpace([string]$response.sha)
            }
        }
        Write-Ok "GET /v1/file path=$Path отвечает; hasContent=$hasContent shaPresent=$shaPresent"
    } catch {
        $status = Get-HttpStatusCode $_
        Write-Host "GET /v1/file path=$Path FAILED status=$status type=$($_.Exception.GetType().Name). Ошибка без секретов." -ForegroundColor Red
        throw
    }
}

Write-Step "Online Challenges Sync Worker — полная локальная настройка"
Write-Host "Секреты вводятся скрыто, не сохраняются в файлы проекта и не печатаются."
Write-Host "Cloudflare API token + Account ID нужны самому Wrangler; значения не передавать в чат."
Write-Host ""

Write-Host "Cloudflare API token: Account → Workers Scripts → Edit; Account Settings → Read; User Details → Read." -ForegroundColor Yellow
Write-Host "Cloudflare Account ID: Dashboard → выберите аккаунт; ID в URL / правой колонке." -ForegroundColor Yellow
Write-Host "Worker name: $WorkerName"
Write-Host "Repository checks: $RepositoryOwner/$RepositoryName branch=$Branch"
Write-Host "Worker URL: $WorkerUrl"

if (-not (Test-CommandAvailable 'node')) { throw "Нужен Node.js." }
if (-not (Test-CommandAvailable 'npm')) { throw "Нужен npm." }
if (-not (Test-CommandAvailable 'npx')) { throw "Нужен npx." }
if (-not (Test-Path -LiteralPath $WorkerDirectory -PathType Container)) { throw "Не найдена папка worker/sync." }

$wranglerTomlPath = Join-Path $WorkerDirectory 'wrangler.toml'
if (-not (Test-Path -LiteralPath $wranglerTomlPath -PathType Leaf)) { throw "Не найден worker/sync/wrangler.toml." }

$wranglerAvailable = $false
$previousErrorActionPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    $null = & npx wrangler --version
    $wranglerAvailable = ($LASTEXITCODE -eq 0)
} catch {
    $wranglerAvailable = $false
} finally {
    $ErrorActionPreference = $previousErrorActionPreference
}

if (-not $wranglerAvailable) {
    Write-Host "Wrangler не установлен локально." -ForegroundColor Yellow
    if (Read-Confirm "Установить уже объявленную в worker/sync зависимость `wrangler` через `npm install`?" $false) {
        Push-Location $WorkerDirectory
        try { Invoke-Native { npm install } "npm install не удался" } finally { Pop-Location }
    } else {
        throw "Нужен Wrangler. Запустите `npm install` в worker/sync или разрешите установку."
    }
}

$oldCloudflareApiToken = $env:CLOUDFLARE_API_TOKEN
$oldCloudflareAccountId = $env:CLOUDFLARE_ACCOUNT_ID
$cloudflareApiToken = $null
$cloudflareAccountId = $null
$syncKeyPlain = $null
$cloudflareTokenPlain = $null

Push-Location $WorkerDirectory
try {
    Write-Step "Ввод Cloudflare доступа"
    $cloudflareTokenSecure = Read-SecretValue "Cloudflare API token (hidden; not printed)"
    $cloudflareTokenPlain = (ConvertFrom-SecureStringPlain $cloudflareTokenSecure).Trim().Trim('"').Trim("'").Trim()
    $cloudflareTokenSecure.Dispose()
    if ($cloudflareTokenPlain.StartsWith('Bearer ')) { $cloudflareTokenPlain = $cloudflareTokenPlain.Substring(7).Trim() }
    $env:CLOUDFLARE_API_TOKEN = $cloudflareTokenPlain

    $cloudflareAccountSecure = Read-SecretValue "Cloudflare Account ID (hidden; not printed)"
    $cloudflareAccountId = (ConvertFrom-SecureStringPlain $cloudflareAccountSecure).Trim().Trim('"').Trim("'").Trim()
    $cloudflareAccountSecure.Dispose()
    $env:CLOUDFLARE_ACCOUNT_ID = $cloudflareAccountId

    Write-Step "Cloudflare auth check"
    Test-CloudflareApiToken $cloudflareTokenPlain $cloudflareAccountId
    Invoke-Wrangler @('whoami') "Cloudflare auth check failed"

    $existingSecrets = @(Get-WranglerSecretNames)
    Write-Step "Уже заданные secrets (только имена)"
    if ($existingSecrets.Count -eq 0) {
        Write-Host "Список пустой или не распознан; продолжаем."
    } else {
        $existingSecrets | ForEach-Object { Write-Host "- $_" }
    }

    Write-Step "Sync key"
    Write-Host "`SYNC_KEY` в Cloudflare должен совпадать с `X-Sync-Key` в Android-приложении." -ForegroundColor Yellow
    $syncKeySource = Read-WithDefault "`SYNC_KEY` уже задан и совпадает с app? если да - оставить; если нет - задать новый [keep/set]" "keep"
    $syncKeySecure = Read-SecretValue "X-Sync-Key / SYNC_KEY value (hidden; not printed); value currently saved in app or new value"
    $syncKeyPlain = ConvertFrom-SecureStringPlain $syncKeySecure
    $syncKeySecure.Dispose()

    if ($syncKeySource -match '^(?i)(set|s|new|новый)$') {
        Put-CloudflareSecret 'SYNC_KEY' $syncKeyPlain
    } elseif ($existingSecrets -notcontains 'SYNC_KEY') {
        Write-Host "`SYNC_KEY` ещё не виден в списке; задаю его." -ForegroundColor Yellow
        Put-CloudflareSecret 'SYNC_KEY' $syncKeyPlain
    } else {
        Write-Ok "`SYNC_KEY` не меняется; значение нужно для проверки, но не выводится"
    }

    Write-Step "GitHub App"
    Write-Host "GitHub App → General → App ID."
    Write-Host "GitHub App → Install App → ваш repo; permissions `Contents: Read and write`." -ForegroundColor Yellow
    Write-Host "Installation ID: после установки URL `.../settings/installations/123`; ID=123. Если только одна установка можно оставить пустым только если secret уже задан." -ForegroundColor Yellow

    Ensure-Secret $existingSecrets 'GITHUB_APP_ID' 'GitHub App ID (hidden; not printed)'
    Ensure-Secret $existingSecrets 'GITHUB_INSTALLATION_ID' 'GitHub App Installation ID (hidden; not printed)'

    if ($existingSecrets -contains 'GITHUB_PRIVATE_KEY') {
        if (Read-Confirm 'GITHUB_PRIVATE_KEY уже задан. Оставить текущее значение?' $true) {
            Write-Ok 'GITHUB_PRIVATE_KEY уже задан'
        } else {
            $privateKey = Read-GitHubPrivateKeyPem
            try { Put-CloudflareSecret 'GITHUB_PRIVATE_KEY' $privateKey } finally { $privateKey = $null }
        }
    } else {
        $privateKey = Read-GitHubPrivateKeyPem
        try { Put-CloudflareSecret 'GITHUB_PRIVATE_KEY' $privateKey } finally { $privateKey = $null }
    }

    Write-Step "Переменные repo/branch в wrangler.toml"
    $wranglerToml = [IO.File]::ReadAllText($wranglerTomlPath)
    $configuredWorkerName = Get-TomlSimpleValue $wranglerToml 'name'
    $configuredOwner = Get-TomlSimpleValue $wranglerToml 'GITHUB_OWNER'
    $configuredRepo = Get-TomlSimpleValue $wranglerToml 'GITHUB_REPO'
    $configuredBranch = Get-TomlSimpleValue $wranglerToml 'SYNC_BRANCH'

    Write-Host "name=$configuredWorkerName"
    Write-Host "GITHUB_OWNER=$configuredOwner"
    Write-Host "GITHUB_REPO=$configuredRepo"
    Write-Host "SYNC_BRANCH=$configuredBranch"
    Write-Host "workers_dev=$($wranglerToml.Contains('workers_dev = true'))"
    Write-Host "SYNC_RATE_LIMITER=$($wranglerToml.Contains('SYNC_RATE_LIMITER'))"
    Write-Host "SYNC_DELETE_LIMITER=$($wranglerToml.Contains('SYNC_DELETE_LIMITER'))"

    if ($configuredWorkerName -ne $WorkerName) { throw "`wrangler.toml` name='$configuredWorkerName', запрошен WorkerName='$WorkerName'." }
    if ($configuredOwner -ne $RepositoryOwner) { throw "`wrangler.toml` GITHUB_OWNER='$configuredOwner', запрошено '$RepositoryOwner'." }
    if ($configuredRepo -ne $RepositoryName) { throw "`wrangler.toml` GITHUB_REPO='$configuredRepo', запрошено '$RepositoryName'." }
    if ($configuredBranch -ne $Branch) { throw "`wrangler.toml` SYNC_BRANCH='$configuredBranch', запрошено '$Branch'." }

    Write-Step "Deploy Worker"
    Invoke-Wrangler @('deploy') "Wrangler deploy failed"

    Check-WorkerHealth
    Check-WorkerFile $syncKeyPlain 'data/v2/index.json'
    Check-WorkerFile $syncKeyPlain 'data/catalog.json'
    Check-WorkerFile $syncKeyPlain 'data/standings.json'

    Write-Step "Deployments"
    Invoke-Wrangler @('deployments', 'list') "Wrangler deployments list failed"

    Write-Step "Готово"
    Write-Ok "Worker задеплоен; безопасные проверки /health + /v1/file прошли"
    Write-Host "Проверьте полную sync в Android 1.6.12+: Проверить → Синхронизировать → Копировать лог."
    Write-Host "Для логов сервера запустите отдельно: npx wrangler tail $WorkerName"
    Write-Host "Не публикуйте логи с secrets / X-Sync-Key / Authorization / GITHUB_PRIVATE_KEY."
} finally {
    $syncKeyPlain = $null
    $cloudflareAccountId = $null
    $cloudflareTokenPlain = $null
    $env:CLOUDFLARE_API_TOKEN = $oldCloudflareApiToken
    $env:CLOUDFLARE_ACCOUNT_ID = $oldCloudflareAccountId
    Pop-Location
    [GC]::Collect()
}
