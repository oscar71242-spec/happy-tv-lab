# 在 Windows 內建的 PowerShell 產生幸福電視的固定簽章金鑰。不需要安裝任何軟體，也不會連網。
# 密碼只在這台電腦輸入，不會顯示、不會寫進檔案。請自行另外備份 happytv.pfx 與密碼。
param([string]$OutDir = "", [string]$RehearsalPassword = "")
$ErrorActionPreference = "Stop"
if (-not $OutDir) { $OutDir = Join-Path ([Environment]::GetFolderPath("MyDocuments")) "HappyTV-Key" }
$pfx = Join-Path $OutDir "happytv.pfx"
$text = Join-Path $OutDir "happytv-base64.txt"
if (Test-Path $pfx) { throw "已經有金鑰了：$pfx 。為了避免蓋掉，沒有做任何事。" }

if ($RehearsalPassword) {
    $password = ConvertTo-SecureString $RehearsalPassword -AsPlainText -Force
} else {
    $password = Read-Host "請輸入新的金鑰密碼（至少 12 個字，輸入時不會顯示）" -AsSecureString
    $again = Read-Host "請再輸入一次" -AsSecureString
    $a = (New-Object Net.NetworkCredential("", $password)).Password
    $b = (New-Object Net.NetworkCredential("", $again)).Password
    if ($a -cne $b) { throw "兩次輸入不一樣，沒有產生金鑰。請重新執行。" }
    if ($a.Length -lt 12 -or $a -notmatch '^[\x21-\x7E]+$') { throw "密碼至少 12 個字，只能用英文、數字和符號，不能有空格。請重新執行。" }
    Remove-Variable a, b
}

New-Item -ItemType Directory -Force $OutDir | Out-Null
$cert = New-SelfSignedCertificate -Type Custom -Subject "CN=Happy TV" -KeyAlgorithm RSA -KeyLength 3072 `
    -HashAlgorithm SHA256 -KeyExportPolicy Exportable -NotAfter (Get-Date).AddYears(30) -CertStoreLocation "Cert:\CurrentUser\My"
try {
    Export-PfxCertificate -Cert $cert -FilePath $pfx -Password $password -ChainOption EndEntityCertOnly | Out-Null
} finally {
    # 金鑰只留在 happytv.pfx，不留在 Windows 的憑證清單。
    Remove-Item "Cert:\CurrentUser\My\$($cert.Thumbprint)" -DeleteKey
}
[IO.File]::WriteAllText($text, [Convert]::ToBase64String([IO.File]::ReadAllBytes($pfx)))
$sha = [Security.Cryptography.SHA256]::Create().ComputeHash($cert.RawData)
$print = -join ($sha | ForEach-Object { $_.ToString("x2") })
Write-Host ""
Write-Host "完成。檔案在：$OutDir"
Write-Host "簽章指紋（可以公開）：$print"
if ($RehearsalPassword) { [IO.File]::WriteAllText((Join-Path $OutDir "fingerprint.txt"), $print) }
