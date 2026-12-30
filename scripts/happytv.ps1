# 幸福電視桌電簽章程式。只使用 Windows 內建功能與兩個官方免費工具；不修改系統設定，不需要管理員權限。
#
#   happytv.ps1 tools                         下載並核對官方工具
#   happytv.ps1 key                           產生固定簽章金鑰（只做一次）
#   happytv.ps1 check-backup -File 備份檔     確認備份讀得到、打得開，而且是同一把金鑰
#   happytv.ps1 sign -File 下載的zip          簽章一個已經複審的測試版
#
# 密碼只在畫面上詢問，不會顯示，也不會放進參數、環境變數、檔案、紀錄或剪貼簿。
# Rehearsal 開頭的參數只供雲端用拋棄式金鑰演練，不能用在正式位置。
param(
    [ValidateSet("help", "tools", "key", "check-backup", "sign")][string]$Command = "help",
    [string]$File = "", [string]$Approved = "", [string]$OutDir = "",
    [string]$RehearsalRoot = "", [string]$RehearsalInput = "", [string]$RehearsalUrl = ""
)
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem

$rehearsal = [bool]$RehearsalRoot
if (($RehearsalInput -or $RehearsalUrl) -and -not $rehearsal) { throw "演練參數不能用在正式位置。" }
$root = if ($rehearsal) { (Resolve-Path $RehearsalRoot).Path } else { $env:LOCALAPPDATA }
if ($rehearsal -and $root.TrimEnd("\") -eq $env:LOCALAPPDATA.TrimEnd("\")) { throw "演練不能使用正式位置。" }
$keyDir = Join-Path $root "HappyTV-Key"
$toolDir = Join-Path $root "HappyTV-Tools"
$pfx = Join-Path $keyDir "happytv.pfx"
$printFile = Join-Path $keyDir "fingerprint.txt"

$tools = @(
    @{ Name = "jre.zip"; Size = 43874958; Sha256 = "739d8f2fd286dc2736d55cc8c9260980baefd275ad48cda242335bb0f08e0795"
       Url = "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jre_x64_windows_hotspot_17.0.21.1_2.zip" }
    @{ Name = "build-tools.zip"; Size = 58699878; Sha256 = "aa1095cb14d83e483818a748a2c06faaeb8e601561b06a356a119a1b2ca280d3"
       Url = "https://dl.google.com/android/repository/build-tools_r36_windows.zip" }
)

function Get-Sha([string]$path) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
function Get-Print([byte[]]$raw) { -join ([Security.Cryptography.SHA256]::Create().ComputeHash($raw) | ForEach-Object { $_.ToString("x2") }) }
function Full([string]$path) { $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($path) }

function Test-Tool($tool, [string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { throw "找不到工具 $($tool.Name)，請先執行 tools。" }
    if ((Get-Item -LiteralPath $path).Length -ne $tool.Size -or (Get-Sha $path) -ne $tool.Sha256) { throw "工具 $($tool.Name) 的內容與核對過的官方版本不同，已停止。" }
}

function Read-Password([string]$text) {
    if ($rehearsal) { return ConvertTo-SecureString (Get-Content -LiteralPath $RehearsalInput -TotalCount 1) -AsPlainText -Force }
    Read-Host $text -AsSecureString
}

function Test-KeyFolder {
    $me = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $acl = Get-Acl -LiteralPath $keyDir
    $who = @($acl.Access | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value })
    if (-not $acl.AreAccessRulesProtected -or $who.Count -ne 1 -or $who[0] -ne $me) { throw "金鑰資料夾的權限不是只有目前使用者，已停止。" }
}

if ($Command -eq "tools") {
    if (-not $rehearsal) {
        Write-Host "將下載兩個官方免費工具，合計約 100 MB，放在：$toolDir"
        Write-Host "1. Eclipse Temurin Java 執行環境（GPLv2 附 Classpath 例外）"
        Write-Host "2. Google Android Build Tools，使用條款：https://developer.android.com/studio/terms"
        if ((Read-Host "同意條款並下載，請輸入 YES") -cne "YES") { throw "沒有下載任何東西。" }
    }
    New-Item -ItemType Directory -Force $toolDir | Out-Null
    foreach ($tool in $tools) {
        $path = Join-Path $toolDir $tool.Name
        if (Test-Path -LiteralPath $path) { Test-Tool $tool $path; Write-Host "已經有正確的 $($tool.Name)"; continue }
        $part = "$path.part"
        try {
            $url = if ($RehearsalUrl) { $RehearsalUrl } else { $tool.Url }
            Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $part
            Test-Tool $tool $part
            Move-Item -LiteralPath $part -Destination $path
        } finally {
            if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        }
        Write-Host "已下載並核對 $($tool.Name)"
    }
    Write-Host "完成。工具已準備好。"
    return
}

if ($Command -eq "key") {
    foreach ($cloud in $env:OneDrive, $env:OneDriveConsumer, $env:OneDriveCommercial) {
        if ($cloud -and "$keyDir\".StartsWith("$($cloud.TrimEnd('\'))\", [StringComparison]::OrdinalIgnoreCase)) { throw "這個位置會同步到雲端，不能放金鑰：$keyDir" }
    }
    if ((Test-Path -LiteralPath $keyDir) -and @(Get-ChildItem -LiteralPath $keyDir -Force).Count) { throw "資料夾已經有檔案：$keyDir 。為了避免蓋掉金鑰，沒有做任何事。" }
    $password = Read-Password "請輸入新的金鑰密碼（至少 12 個字，輸入時不會顯示）"
    $again = Read-Password "請再輸入一次"
    $a = (New-Object Net.NetworkCredential("", $password)).Password
    $b = (New-Object Net.NetworkCredential("", $again)).Password
    if ($a -cne $b) { throw "兩次輸入不一樣，沒有產生金鑰。請重新執行。" }
    if ($a.Length -lt 12 -or $a -notmatch '^[\x21-\x7E]+$') { throw "密碼至少 12 個字，只能用英文、數字和符號，不能有空格。請重新執行。" }
    Remove-Variable a, b
    New-Item -ItemType Directory -Force $keyDir | Out-Null
    $acl = New-Object Security.AccessControl.DirectorySecurity
    $acl.SetAccessRuleProtection($true, $false)
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule([Security.Principal.WindowsIdentity]::GetCurrent().User, "FullControl", "ContainerInherit, ObjectInherit", "None", "Allow")))
    (Get-Item -LiteralPath $keyDir).SetAccessControl($acl)
    Test-KeyFolder
    $cert = New-SelfSignedCertificate -Type Custom -Subject "CN=Happy TV" -KeyAlgorithm RSA -KeyLength 3072 `
        -HashAlgorithm SHA256 -KeyExportPolicy Exportable -NotAfter (Get-Date).AddYears(30) -CertStoreLocation "Cert:\CurrentUser\My"
    try {
        Export-PfxCertificate -Cert $cert -FilePath $pfx -Password $password -ChainOption EndEntityCertOnly | Out-Null
    } finally {
        # 金鑰只留在 happytv.pfx，不留在 Windows 的憑證清單。
        Remove-Item "Cert:\CurrentUser\My\$($cert.Thumbprint)" -DeleteKey
    }
    $print = Get-Print $cert.RawData
    [IO.File]::WriteAllText($printFile, $print)
    Write-Host "完成。金鑰在：$pfx"
    Write-Host "簽章指紋（可以公開）：$print"
    Write-Host "請立刻備份 happytv.pfx，再用 check-backup 確認。密碼要另外保存。"
    return
}

if ($Command -eq "check-backup") {
    Test-KeyFolder
    $copy = (Resolve-Path -LiteralPath $File).Path
    if ($copy -eq $pfx) { throw "這是原本的金鑰，不是備份。" }
    if ((Get-Sha $copy) -ne (Get-Sha $pfx)) { throw "備份的內容和金鑰不同，不能當作備份。" }
    try {
        $opened = New-Object Security.Cryptography.X509Certificates.X509Certificate2($copy, (Read-Password "請輸入金鑰密碼（輸入時不會顯示）"),
            [Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
    } catch { throw "備份打不開，密碼可能不對。" }
    if (-not $opened.HasPrivateKey -or (Get-Print $opened.RawData) -ne [IO.File]::ReadAllText($printFile)) { throw "備份裡不是同一把金鑰。" }
    Write-Host "備份正確：內容相同、密碼打得開、指紋相符。"
    return
}

if ($Command -eq "sign") {
    if (-not $rehearsal -and ([Console]::IsInputRedirected -or [Console]::IsOutputRedirected)) { throw "請直接在 PowerShell 視窗執行，否則密碼可能會顯示出來。" }
    Test-KeyFolder
    $print = [IO.File]::ReadAllText($printFile)
    if ($print -notmatch '^[0-9a-f]{64}$') { throw "金鑰指紋檔不正確。" }
    if (-not $Approved) { $Approved = Read-Host "請貼上 ChatGPT 複審通過的核對碼" }
    if ($Approved.Trim() -cnotmatch '^([0-9a-f]{40})/([0-9]+)/([0-9]+)/([0-9a-f]{64})$') { throw "核對碼的格式不對，沒有簽章。" }
    $commit, $run, $attempt, $tested = $Matches[1..4]
    $zip = (Resolve-Path -LiteralPath $File).Path
    if (-not $OutDir) { $OutDir = Join-Path $env:USERPROFILE "Downloads\HappyTV-$($commit.Substring(0, 7))" }
    $OutDir = Full $OutDir
    if (Test-Path -LiteralPath $OutDir) { throw "輸出資料夾已經存在，為了避免蓋掉檔案，沒有簽章：$OutDir" }
    $work = Join-Path (Split-Path $OutDir) (".happytv-work-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory $work | Out-Null
    try {
        # 每次都重新核對並解開工具，避免解開後的檔案被改過。
        foreach ($tool in $tools) {
            Test-Tool $tool (Join-Path $toolDir $tool.Name)
            [IO.Compression.ZipFile]::ExtractToDirectory((Join-Path $toolDir $tool.Name), (Join-Path $work $tool.Name.Replace(".zip", "")))
        }
        $java = @(Get-ChildItem (Join-Path $work "jre") -Directory)[0].FullName + "\bin\java.exe"
        $bt = @(Get-ChildItem (Join-Path $work "build-tools") -Directory)[0].FullName
        $jar = "$bt\lib\apksigner.jar"

        $in = Join-Path $work "in"
        $archive = [IO.Compression.ZipFile]::OpenRead($zip)
        try { $names = @($archive.Entries | ForEach-Object FullName | Sort-Object) } finally { $archive.Dispose() }
        if (($names -join "|") -cne "manifest.txt|report.txt|tv.apk") { throw "下載的檔案內容不對，應該只有 tv.apk、report.txt、manifest.txt。" }
        [IO.Compression.ZipFile]::ExtractToDirectory($zip, $in)
        $report = [IO.File]::ReadAllLines("$in\report.txt")
        if ((Get-Sha "$in\tv.apk") -ne $tested) { throw "APK 和複審通過的不是同一個檔案，沒有簽章。" }
        foreach ($line in "commit: $commit", "run: $run", "attempt: $attempt", "apk-sha256: $tested") {
            $key = $line.Split(":")[0]
            if (@($report | Where-Object { $_ -clike "${key}: *" }).Count -ne 1 -or $report -cnotcontains $line) { throw "報告和核對碼不一致（$key），沒有簽章。" }
        }

        function Get-Signer([string]$path) {
            $text = @(& $java -jar $jar verify --verbose --print-certs --min-sdk-version 28 $path)
            if ($LASTEXITCODE) { throw "簽章驗證沒有通過。" }
            foreach ($need in "Verified using v2 scheme (APK Signature Scheme v2): true", "Number of signers: 1") {
                if ($text -cnotcontains $need) { throw "簽章驗證結果不符：$need" }
            }
            $found = @($text | ForEach-Object { if ($_ -match 'certificate SHA-256 digest: ([0-9a-f]{64})$') { $Matches[1] } } | Sort-Object -Unique)
            if ($found.Count -ne 1) { throw "簽章憑證的數量不對。" }
            if ($text -cnotcontains "Verified using v3 scheme (APK Signature Scheme v3): true") { $script:v3 = $false } else { $script:v3 = $true }
            $found[0]
        }
        if ((Get-Signer "$in\tv.apk") -eq $print) { throw "測試版不應該使用固定金鑰。" }

        $out = Join-Path $work "out"
        New-Item -ItemType Directory $out | Out-Null
        $apk = "$out\tv.apk"
        $signArgs = "-jar", $jar, "sign", "--ks", $pfx, "--ks-type", "PKCS12", "--v1-signing-enabled", "false", "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "true", "--v4-signing-enabled", "false", "--out", $apk, "$in\tv.apk"
        Write-Host "接下來請輸入金鑰密碼（輸入時不會顯示任何字）。"
        # 不可以接走這個指令的輸出，否則密碼會顯示在畫面上。
        if ($rehearsal) {
            # 避免 Windows 在轉接的密碼前面多加看不見的字元；正式操作由 apksigner 直接詢問，不經過這裡。
            $OutputEncoding = New-Object Text.ASCIIEncoding
            [Console]::InputEncoding = New-Object Text.ASCIIEncoding
            Get-Content -LiteralPath $RehearsalInput | & $java $signArgs
        } else { & $java $signArgs }
        if ($LASTEXITCODE -or -not (Test-Path -LiteralPath $apk)) { throw "簽章失敗，密碼可能不對。沒有留下任何輸出。" }

        if ((Get-Signer $apk) -ne $print -or -not $v3) { throw "簽章不是預期的固定金鑰。" }
        & "$bt\zipalign.exe" -c 4 $apk
        if ($LASTEXITCODE) { throw "檔案對齊檢查沒有通過。" }

        function Get-Contents([string]$path) {
            $z = [IO.Compression.ZipFile]::OpenRead($path)
            try {
                foreach ($e in $z.Entries) {
                    $s = $e.Open()
                    try { $h = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($s)) } finally { $s.Dispose() }
                    "$($e.FullName)|$($e.Length)|$($e.CompressedLength)|$h"
                }
            } finally { $z.Dispose() }
        }
        $before = @(Get-Contents "$in\tv.apk")
        $after = @(Get-Contents $apk)
        $unique = @($before | ForEach-Object { $_.Split("|")[0] } | Sort-Object -Unique -CaseSensitive)
        if (-not $before.Count -or $unique.Count -ne $before.Count) { throw "APK 是空的或有重複檔名。" }
        if (($before -join "`n") -cne ($after -join "`n")) { throw "簽章前後的內容不同。" }

        $sha = Get-Sha $apk
        $lines = foreach ($line in $report) {
            if ($line -clike "apk-sha256: *") { "apk-sha256: $sha"; "tested-apk-sha256: $tested" }
            elseif ($line -clike "cert-sha256: *") { "cert-sha256: $print" }
            elseif ($line -clike "size: *") { "size: $((Get-Item -LiteralPath $apk).Length)" }
            else { $line }
        }
        [IO.File]::WriteAllText("$out\report.txt", ($lines -join "`n") + "`n")
        # 全部通過才一次移到正式位置。
        [IO.Directory]::Move($out, $OutDir)
        Write-Host ""
        Write-Host "完成。$($before.Count) 個檔案的內容和測試版完全相同。"
        Write-Host "檔案在：$OutDir"
        Write-Host "簽章指紋：$print"
        Write-Host "簽章後 SHA-256：$sha"
        Write-Host "請把上面這兩行記下來，之後要和公開下載的檔案核對。"
    } finally {
        Remove-Item -LiteralPath $work -Recurse -Force
    }
    return
}

Get-Content -LiteralPath $PSCommandPath -Encoding UTF8 -TotalCount 9 | ForEach-Object { $_.TrimStart("#") }
