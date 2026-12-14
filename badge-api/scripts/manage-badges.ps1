<#
.SYNOPSIS
    Выдача, отзыв и просмотр значков Driggy через защищённый админ-эндпоинт Worker API.
.EXAMPLE
    $env:DRIGGY_ADMIN_SECRET = "ваш_секрет"
    .\manage-badges.ps1 -ApiUrl "https://driggy-badge-api.example.workers.dev" -Action grant -Uid "7703223534797898774" -BadgeId "tester"
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$ApiUrl,

    [Parameter(Mandatory = $true)]
    [ValidateSet("grant", "revoke", "snapshot", "health")]
    [string]$Action,

    [string]$Uid = "",
    [string]$BadgeId = "tester",
    [string]$AdminSecret = $env:DRIGGY_ADMIN_SECRET
)

$base = $ApiUrl.TrimEnd('/')

if ($Action -eq "health") {
    Invoke-RestMethod -Method Get -Uri "$base/health" | ConvertTo-Json -Depth 5
    exit 0
}

if ($Action -eq "snapshot") {
    Invoke-RestMethod -Method Get -Uri "$base/v1/badges/snapshot" | ConvertTo-Json -Depth 6
    exit 0
}

if ([string]::IsNullOrWhiteSpace($Uid)) {
    throw "Для действия '$Action' необходимо указать параметр -Uid (публичный числовой UID TikTok)."
}

if ([string]::IsNullOrWhiteSpace($AdminSecret)) {
    $sec = Read-Host "Введите ADMIN_SECRET" -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try {
        $AdminSecret = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
    }
}

$endpoint = if ($Action -eq "grant") { "$base/v1/admin/badges/grant" } else { "$base/v1/admin/badges/revoke" }
$payload = @{
    uid      = $Uid.Trim()
    badge_id = $BadgeId.Trim()
} | ConvertTo-Json -Compress

$headers = @{
    "Authorization" = "Bearer $AdminSecret"
    "Content-Type"  = "application/json"
}

$resp = Invoke-RestMethod -Method Post -Uri $endpoint -Headers $headers -Body $payload
$resp | ConvertTo-Json -Depth 5
