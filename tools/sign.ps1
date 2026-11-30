param(
    [ValidateSet("sign", "cert")]
    [string]$Mode = "sign",
    [string]$ExePath = ""
)

$ErrorActionPreference = "Stop"

# 仓库根目录：本脚本放在 tools\ 下，上一级就是仓库根
$root      = Split-Path -Parent $PSScriptRoot
$subject   = "CN=NewFogL Code Signing"
$certsDir  = Join-Path $root "newfogl-launcher\certs"
$cerPath   = Join-Path $certsDir "NewFogL-codesign.cer"
$pfxPath   = Join-Path $certsDir "codesign.pfx"

# 时间戳服务器逐个尝试：国内网络下单一服务器经常连不上，
# 全部失败时退回不带时间戳签名，不让构建流程因为网络问题中断
$timestampServers = @(
    "http://timestamp.digicert.com",
    "http://timestamp.sectigo.com",
    "http://time.certum.pl"
)

<#
.SYNOPSIS
    取当前用户个人证书库里最新的 NewFogL 代码签名证书。

.DESCRIPTION
    只认带私钥、Subject 完全匹配的一张；同 Subject 有多张时取到期时间最晚的。
#>
function Get-LeafCert {
    Get-ChildItem Cert:\CurrentUser\My |
        Where-Object { $_.Subject -eq $subject -and $_.HasPrivateKey } |
        Sort-Object NotAfter -Descending |
        Select-Object -First 1
}

<#
.SYNOPSIS
    在 Windows SDK 里找 x64 版 signtool.exe。

.DESCRIPTION
    按目录名排序取最新的一套 SDK；找不到返回 $null。
#>
function Find-SignTool {
    $kitRoot = Join-Path ${env:ProgramFiles(x86)} "Windows Kits\10\bin"
    if (-not (Test-Path $kitRoot)) {
        return $null
    }
    $found = Get-ChildItem $kitRoot -Recurse -Filter signtool.exe -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -like "*\x64\signtool.exe" } |
        Sort-Object FullName
    if (-not $found) {
        return $null
    }
    return $found[-1].FullName
}

if ($Mode -eq "cert") {
    $cert = Get-LeafCert
    if ($cert) {
        Write-Host "[信息] 已存在证书，直接复用: $($cert.Thumbprint)"
    } else {
        Write-Host "[信息] 生成自签名代码签名证书（有效期 3 年）..."
        $cert = New-SelfSignedCertificate -Type CodeSigningCert -Subject $subject `
            -CertStoreLocation Cert:\CurrentUser\My `
            -KeyExportPolicy Exportable `
            -HashAlgorithm SHA256 `
            -NotAfter (Get-Date).AddYears(3)
        Write-Host "[完成] 已生成: $($cert.Thumbprint)"
    }

    New-Item -ItemType Directory -Force -Path $certsDir | Out-Null
    Export-Certificate -Cert $cert -FilePath $cerPath -Type CERT | Out-Null
    Write-Host "[信息] 公钥证书已导出: $cerPath"

    # 自签名证书要进"受信任根"才认链，进"受信任发布者"才不提示未知发布者
    foreach ($storeName in @("Root", "TrustedPublisher")) {
        try {
            $store = New-Object System.Security.Cryptography.X509Certificates.X509Store($storeName, "CurrentUser")
            $store.Open("ReadWrite")
            $store.Add($cert)
            $store.Close()
            Write-Host "[信息] 已加入当前用户证书库: $storeName"
        } catch {
            Write-Host "[警告] 写入 $storeName 失败: $($_.Exception.Message)"
        }
    }

    Write-Host ""
    Write-Host "删除这张证书的方法:"
    Write-Host "  certutil -user -delstore My $($cert.Thumbprint)"
    Write-Host "  certutil -user -delstore Root $($cert.Thumbprint)"
    Write-Host "  certutil -user -delstore TrustedPublisher $($cert.Thumbprint)"
    exit 0
}

if (-not $ExePath) {
    $ExePath = Join-Path $root "newfogl-launcher\build\Release\NewFogL.exe"
}
if (-not (Test-Path $ExePath)) {
    Write-Host "[错误] 找不到待签名文件: $ExePath"
    exit 1
}

$signtool = Find-SignTool
if (-not $signtool) {
    Write-Host "[错误] 找不到 signtool.exe，需要安装 Windows SDK"
    exit 1
}

# 优先走 pfx（换成 OV/EV 证书后把文件放进 certs\codesign.pfx 即可，无需改脚本）
if (Test-Path $pfxPath) {
    if (-not $env:NEWFOGL_SIGN_PASS) {
        Write-Host "[错误] 使用 pfx 签名需要先设置环境变量 NEWFOGL_SIGN_PASS"
        exit 1
    }
    $certArgs = @("/f", $pfxPath, "/p", $env:NEWFOGL_SIGN_PASS)
    Write-Host "[信息] 证书来源: pfx ($pfxPath)"
} else {
    $cert = Get-LeafCert
    if (-not $cert) {
        Write-Host "[错误] 证书库里没有 NewFogL 代码签名证书，先执行: sign.bat cert"
        exit 1
    }
    $certArgs = @("/sha1", $cert.Thumbprint)
    Write-Host "[信息] 证书来源: 证书库 ($($cert.Thumbprint))"
}

# 反复签名会叠出多个签名块，先清掉旧的
$existing = Get-AuthenticodeSignature -FilePath $ExePath
if ($existing.Status -ne "NotSigned") {
    & $signtool remove /s $ExePath | Out-Null
}

$baseArgs = @("sign", "/fd", "SHA256") + $certArgs + @("/v", $ExePath)
$signed = $false

foreach ($server in $timestampServers) {
    Write-Host "[信息] 尝试时间戳服务器: $server"
    & $signtool @($baseArgs + @("/td", "SHA256", "/tr", $server))
    if ($LASTEXITCODE -eq 0) {
        $signed = $true
        break
    }
    Write-Host "[警告] 该服务器不可用"
}

if (-not $signed) {
    Write-Host "[警告] 所有时间戳服务器都不可用，改为不带时间戳签名"
    Write-Host "        签名在证书到期前有效，证书续期后旧签名会失效"
    & $signtool @baseArgs
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[失败] 签名失败，退出码 $LASTEXITCODE"
        exit $LASTEXITCODE
    }
}

& $signtool verify /pa /v $ExePath
if ($LASTEXITCODE -ne 0) {
    Write-Host "[失败] 签名校验未通过，退出码 $LASTEXITCODE"
    exit $LASTEXITCODE
}

Write-Host "[完成] 已签名并通过校验"
exit 0
