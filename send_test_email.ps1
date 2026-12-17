param(
    [string]$To = ""
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$cfg = @{}
foreach ($file in @(".env", ".transitx_mail.env")) {
    if (Test-Path $file) {
        Write-Host "[1/4] Loading $file..."
        Get-Content $file | ForEach-Object {
            $line = $_.Trim()
            if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
                $idx = $line.IndexOf("=")
                $k = $line.Substring(0, $idx).Trim()
                $v = $line.Substring($idx + 1).Trim().Trim('"').Trim("'")
                if ($v) { $cfg[$k] = $v }
            }
        }
    }
}

foreach ($k in @("MAIL_HOST","SMTP_HOST","MAIL_PORT","SMTP_PORT","MAIL_USERNAME","SMTP_USER","MAIL_PASSWORD","SMTP_PASSWORD","SMTP_PASS","MAIL_FROM","SMTP_FROM")) {
    $envVal = [Environment]::GetEnvironmentVariable($k)
    if ($envVal) { $cfg[$k] = $envVal.Trim() }
}

$smtpHost = if ($cfg["SMTP_HOST"]) { $cfg["SMTP_HOST"] } elseif ($cfg["MAIL_HOST"]) { $cfg["MAIL_HOST"] } else { "smtp.gmail.com" }
$port = if ($cfg["SMTP_PORT"]) { [int]$cfg["SMTP_PORT"] } elseif ($cfg["MAIL_PORT"]) { [int]$cfg["MAIL_PORT"] } else { 587 }
$user = if ($cfg["SMTP_USER"]) { $cfg["SMTP_USER"] } elseif ($cfg["MAIL_USERNAME"]) { $cfg["MAIL_USERNAME"] } else { "" }
$pass = if ($cfg["SMTP_PASS"]) { $cfg["SMTP_PASS"] } elseif ($cfg["SMTP_PASSWORD"]) { $cfg["SMTP_PASSWORD"] } elseif ($cfg["MAIL_PASSWORD"]) { $cfg["MAIL_PASSWORD"] } else { "" }
$from = if ($cfg["MAIL_FROM"]) { $cfg["MAIL_FROM"] } elseif ($cfg["SMTP_FROM"]) { $cfg["SMTP_FROM"] } else { $user }

if ($smtpHost -eq "smtp.gmail.com" -and $pass) {
    $pass = ($pass -replace "\s+", "")
}
if (-not $To) {
    $To = $user
}

Write-Host "[2/4] Effective SMTP config: host='$smtpHost', port=$port, user='$user', from='$from', to='$To', passwordSet=$([bool]$pass)"
if (-not $smtpHost -or -not $user -or -not $pass -or -not $To) {
    Write-Error "Missing SMTP settings. Create .env from .env.example and fill SMTP_USER and SMTP_PASS."
    exit 1
}

try {
    Write-Host "[3/4] Sending one SMTP test email..."
    $msg = New-Object System.Net.Mail.MailMessage($from, $To)
    $msg.Subject = "TRANSITX SMTP Test Email"
    $msg.Body = "This is a test email from TRANSITX confirming SMTP delivery is working."

    $client = New-Object System.Net.Mail.SmtpClient($smtpHost, $port)
    $client.EnableSsl = $true
    $client.Credentials = New-Object System.Net.NetworkCredential($user, $pass)
    $client.Timeout = 10000
    $client.Send($msg)
    Write-Host "[4/4] SUCCESS: Email accepted by SMTP server for $To."
} catch {
    Write-Host "[4/4] FAILED: $($_.Exception.Message)" -ForegroundColor Red
    if ($_.Exception.InnerException) {
        Write-Host "Inner error: $($_.Exception.InnerException.Message)" -ForegroundColor Red
    }
    exit 1
}
