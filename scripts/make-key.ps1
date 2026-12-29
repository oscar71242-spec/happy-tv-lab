# 在 Windows 內建的 PowerShell 產生幸福電視的固定簽章金鑰。不需要安裝任何軟體，也不會連網。
# 密碼只在這台電腦輸入，不會顯示、不會寫進檔案。請自行另外備份 happytv.pfx 與密碼。
#
# 用法：  make-key.ps1          產生金鑰
#         make-key.ps1 -Copy    把金鑰暫時放到剪貼簿，貼到 GitHub 後按 Enter 就清除
# 剪貼簿的內容等同金鑰本身：只能貼到 GitHub 的 release 環境 Secrets，不可貼到聊天、截圖或任何其他地方。
param([string]$OutDir = "", [string]$RehearsalPassword = "", [switch]$Copy, [switch]$Clear, [switch]$NoWait)
$ErrorActionPreference = "Stop"
# 預設放在本機專用位置，不會被 OneDrive 同步。
if (-not $OutDir) { $OutDir = Join-Path $env:LOCALAPPDATA "HappyTV-Key" }
$OutDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDir)
$pfx = Join-Path $OutDir "happytv.pfx"

function Clear-Key { Add-Type -AssemblyName System.Windows.Forms; [Windows.Forms.Clipboard]::Clear() }
if ($Clear) { Clear-Key; return }
if ($Copy) {
    if (-not (Test-Path $pfx)) { throw "找不到金鑰：$pfx" }
    Add-Type -AssemblyName System.Windows.Forms
    $data = New-Object Windows.Forms.DataObject
    $data.SetText([Convert]::ToBase64String([IO.File]::ReadAllBytes($pfx)))
    # 要求 Windows 不要存進剪貼簿歷程，也不要同步到其他裝置。
    foreach ($name in "ExcludeClipboardContentFromMonitorProcessing", "CanIncludeInClipboardHistory", "CanUploadToCloudClipboard") {
        $data.SetData($name, (New-Object IO.MemoryStream(, [byte[]](0, 0, 0, 0))))
    }
    [Windows.Forms.Clipboard]::SetDataObject($data, $true)
    if ($NoWait) { return }
    try { Read-Host "已放到剪貼簿。請貼到 GitHub 的 Secret 欄位並儲存，完成後回來按 Enter 清除" | Out-Null } finally { Clear-Key }
    Write-Host "剪貼簿已清除。"
    return
}

foreach ($cloud in $env:OneDrive, $env:OneDriveConsumer, $env:OneDriveCommercial) {
    if ($cloud -and "$OutDir\".StartsWith("$cloud\", [StringComparison]::OrdinalIgnoreCase)) { throw "這個位置會同步到雲端，不能放金鑰：$OutDir" }
}
if ((Test-Path $OutDir) -and @(Get-ChildItem $OutDir -Force).Count) { throw "資料夾已經有檔案：$OutDir 。為了避免蓋掉金鑰，沒有做任何事。" }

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
# 只有目前登入的使用者可以打開這個資料夾。
$me = [Security.Principal.WindowsIdentity]::GetCurrent().User
$acl = New-Object Security.AccessControl.DirectorySecurity
$acl.SetAccessRuleProtection($true, $false)
$acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($me, "FullControl", "ContainerInherit, ObjectInherit", "None", "Allow")))
(Get-Item $OutDir).SetAccessControl($acl)
$who = @((Get-Acl $OutDir).Access | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value })
if ($who.Count -ne 1 -or $who[0] -ne $me.Value) { throw "無法限制資料夾權限，沒有產生金鑰。" }
$cert = New-SelfSignedCertificate -Type Custom -Subject "CN=Happy TV" -KeyAlgorithm RSA -KeyLength 3072 `
    -HashAlgorithm SHA256 -KeyExportPolicy Exportable -NotAfter (Get-Date).AddYears(30) -CertStoreLocation "Cert:\CurrentUser\My"
try {
    Export-PfxCertificate -Cert $cert -FilePath $pfx -Password $password -ChainOption EndEntityCertOnly | Out-Null
} finally {
    # 金鑰只留在 happytv.pfx，不留在 Windows 的憑證清單。
    Remove-Item "Cert:\CurrentUser\My\$($cert.Thumbprint)" -DeleteKey
}
$sha = [Security.Cryptography.SHA256]::Create().ComputeHash($cert.RawData)
$print = -join ($sha | ForEach-Object { $_.ToString("x2") })
Write-Host ""
Write-Host "完成。檔案在：$OutDir"
Write-Host "簽章指紋（可以公開）：$print"
if ($RehearsalPassword) { [IO.File]::WriteAllText((Join-Path $OutDir "fingerprint.txt"), $print) }
