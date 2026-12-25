# Standalone Windows installer for jakiri (https://github.com/PfauLabs/jakiri).
# Requires Java 21 or newer on PATH, JAVA_HOME, or JAKIRI_JAVA_HOME.
#
# Usage:
#   irm https://github.com/PfauLabs/jakiri/releases/latest/download/install.ps1 | iex
#   $env:JAKIRI_VERSION = "0.5.7"; irm https://github.com/PfauLabs/jakiri/releases/latest/download/install.ps1 | iex
#
# Environment:
#   JAKIRI_VERSION         release version or tag to install (default: latest release)
#   JAKIRI_HOME            install prefix (default: %LOCALAPPDATA%\jakiri); must be empty,
#                          missing, or an earlier jakiri install
#   JAKIRI_RELEASES_URL    release base URL (default: https://github.com/PfauLabs/jakiri/releases)
#   JAKIRI_NO_MODIFY_PATH  set to 1 to skip updating the user PATH environment variable

$ErrorActionPreference = "Stop"

try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
    # PowerShell 7+ manages TLS automatically.
}

$ReleasesUrl = if ($env:JAKIRI_RELEASES_URL) { $env:JAKIRI_RELEASES_URL.TrimEnd("/") } else { "https://github.com/PfauLabs/jakiri/releases" }
$InstallRoot = if ($env:JAKIRI_HOME) { $env:JAKIRI_HOME } else { Join-Path $env:LOCALAPPDATA "jakiri" }
$Marker = ".jakiri-install"

function Fail([string]$Message) {
    throw "jakiri: $Message"
}

function Assert-Java21 {
    $javaBin = $null
    if ($env:JAKIRI_JAVA_HOME) {
        $javaBin = Join-Path $env:JAKIRI_JAVA_HOME "bin\java.exe"
    } elseif ($env:JAVA_HOME) {
        $javaBin = Join-Path $env:JAVA_HOME "bin\java.exe"
    } else {
        $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
        if ($cmd) { $javaBin = $cmd.Source }
    }

    if (-not $javaBin -or -not (Test-Path -LiteralPath $javaBin -PathType Leaf)) {
        Fail "Java 21 or newer is required; install JDK 21+ and retry"
    }

    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $propsOut = (& $javaBin -XshowSettings:properties -version 2>&1 | Out-String)
    } finally {
        $ErrorActionPreference = $prevPref
    }

    $major = $null
    if ($propsOut -match 'java\.specification\.version\s*=\s*(?:1\.)?(\d+)') {
        $major = [int]$Matches[1]
    } elseif ($propsOut -match 'version\s+"(?:1\.)?(\d+)') {
        $major = [int]$Matches[1]
    }
    if (-not $major -or $major -lt 21) {
        $found = if ($major) { "$major" } else { "unknown" }
        Fail "Java 21 or newer is required (found Java $found at $javaBin)"
    }
}

function Resolve-Version {
    if ($env:JAKIRI_VERSION) {
        $v = $env:JAKIRI_VERSION.Trim()
        if ($v.StartsWith("v")) { return $v }
        return "v$v"
    }

    $latestUrl = "$ReleasesUrl/latest"
    $location = ""
    try {
        $req = [System.Net.HttpWebRequest]::Create($latestUrl)
        $req.AllowAutoRedirect = $false
        $req.Method = "GET"
        $req.UserAgent = "jakiri-installer"
        $resp = $req.GetResponse()
        try {
            $location = $resp.Headers["Location"]
        } finally {
            $resp.Close()
        }
    } catch [System.Net.WebException] {
        if ($_.Exception.Response) {
            $location = $_.Exception.Response.Headers["Location"]
            $_.Exception.Response.Close()
        }
    }

    if (-not $location -or $location -notmatch '/tag/([^/\s]+)$') {
        Fail "could not resolve the latest release from $latestUrl (got '$location'); set `$env:JAKIRI_VERSION = 'X.Y.Z'"
    }
    return $Matches[1]
}

function Test-InstallRootSafe([string]$Root) {
    if (-not (Test-Path -LiteralPath $Root)) {
        return
    }
    $item = Get-Item -LiteralPath $Root -Force
    if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        Fail "refusing to replace ${Root}: it is not a directory. Set JAKIRI_HOME to a dedicated directory."
    }
    if (Test-Path -LiteralPath (Join-Path $Root $Marker) -PathType Leaf) {
        return
    }
    $hasLayout = (Test-Path -LiteralPath (Join-Path $Root "bin\jakiri.bat") -PathType Leaf) -and
                 (Test-Path -LiteralPath (Join-Path $Root "lib\jakiri-classpath.jar") -PathType Leaf)
    if ($hasLayout) {
        return
    }
    $entries = @(Get-ChildItem -LiteralPath $Root -Force)
    if ($entries.Count -eq 0) {
        return
    }
    Fail "refusing to replace ${Root}: it is not empty and holds no jakiri install ($Marker is missing). Set JAKIRI_HOME to an empty or dedicated directory."
}

function Download-File([string]$Url, [string]$OutFile) {
    $prevProgress = $ProgressPreference
    $ProgressPreference = "SilentlyContinue"
    try {
        Invoke-WebRequest -Uri $Url -OutFile $OutFile -UseBasicParsing
    } finally {
        $ProgressPreference = $prevProgress
    }
}

function Verify-Sha256([string]$ArchivePath, [string]$SumsPath, [string]$ArchiveName) {
    $expected = $null
    foreach ($line in @(Get-Content -LiteralPath $SumsPath)) {
        $trimmed = $line.Trim()
        if (-not $trimmed) { continue }
        $parts = @($trimmed -split '\s+', 2)
        if ($parts.Count -lt 2) { continue }
        $name = $parts[1].Trim().TrimStart("*")
        if ($name -eq $ArchiveName) {
            $expected = $parts[0].ToLowerInvariant()
            break
        }
    }
    if (-not $expected) {
        Fail "$ArchiveName not found in SHA256SUMS.txt"
    }
    $actual = (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($expected -ne $actual) {
        Fail "checksum mismatch for $ArchiveName (expected $expected, got $actual)"
    }
}

# [Environment] would read the PATH with its variables filled in and write it back like that, so
# that %JAVA_HOME%\bin no longer follows JAVA_HOME. The registry has the entries as they are.
function Add-ToUserPath([string]$Dir) {
    if ($env:JAKIRI_NO_MODIFY_PATH -eq "1") {
        return $false
    }
    $normDir = $Dir.TrimEnd("\")
    $key = [Microsoft.Win32.Registry]::CurrentUser.CreateSubKey("Environment")
    try {
        $kind = [Microsoft.Win32.RegistryValueKind]::ExpandString
        if ($key.GetValueNames() -contains "Path") { $kind = $key.GetValueKind("Path") }
        $userPath = [string]$key.GetValue("Path", "", [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
        $exists = $false
        foreach ($p in ([Environment]::ExpandEnvironmentVariables($userPath) -split ';')) {
            if ($p.Trim().TrimEnd("\").Equals($normDir, [StringComparison]::OrdinalIgnoreCase)) {
                $exists = $true
                break
            }
        }
        if (-not $exists) {
            $parts = @($userPath -split ';' | Where-Object { $_.Trim() -ne "" })
            $key.SetValue("Path", (($parts + $Dir) -join ';'), $kind)
        }
    } finally {
        $key.Close()
    }
    if (-not $exists) {
        # Programs hear about a change from [Environment] alone, so make one: delete a variable
        # that does not exist. A plain $null would arrive as an empty string.
        [Environment]::SetEnvironmentVariable("JAKIRI_PATH_CHANGED", [NullString]::Value, "User")
    }

    $procParts = @($env:Path -split ';' | Where-Object { $_ -and $_.Trim() -ne "" })
    $inProc = $false
    foreach ($p in $procParts) {
        if ($p.Trim().TrimEnd("\").Equals($normDir, [StringComparison]::OrdinalIgnoreCase)) {
            $inProc = $true
            break
        }
    }
    if (-not $inProc) {
        $env:Path = "$Dir;$env:Path"
    }
    return (-not $exists)
}

function Main {
    Assert-Java21

    $tag = Resolve-Version
    $version = $tag.TrimStart("v")
    $bundle = "jakiri-$version"
    $archive = "$bundle.zip"
    $baseUrl = "$ReleasesUrl/download/$tag"

    Test-InstallRootSafe -Root $InstallRoot

    $tmpDir = Join-Path ([IO.Path]::GetTempPath()) ("jakiri-install-" + [Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
    $stageDir = $null

    try {
        $zipPath = Join-Path $tmpDir $archive
        $sumsPath = Join-Path $tmpDir "SHA256SUMS.txt"

        Write-Host "Installing jakiri $tag..."
        try {
            Download-File -Url "$baseUrl/$archive" -OutFile $zipPath
        } catch {
            Fail "could not download $baseUrl/$archive; check that release $tag exists"
        }
        try {
            Download-File -Url "$baseUrl/SHA256SUMS.txt" -OutFile $sumsPath
        } catch {
            Fail "could not download $baseUrl/SHA256SUMS.txt"
        }

        Verify-Sha256 -ArchivePath $zipPath -SumsPath $sumsPath -ArchiveName $archive

        $parent = Split-Path -Parent $InstallRoot
        if ($parent -and -not (Test-Path -LiteralPath $parent)) {
            New-Item -ItemType Directory -Path $parent -Force | Out-Null
        }

        $stageParent = if ($parent) { $parent } else { $tmpDir }
        $stageDir = Join-Path $stageParent (".jakiri-stage-" + [Guid]::NewGuid().ToString("N"))
        Expand-Archive -LiteralPath $zipPath -DestinationPath $stageDir -Force

        $bundleDir = Join-Path $stageDir $bundle
        if (-not (Test-Path -LiteralPath (Join-Path $bundleDir "bin\jakiri.bat") -PathType Leaf)) {
            Fail "archive $archive does not contain $bundle\bin\jakiri.bat"
        }
        Set-Content -LiteralPath (Join-Path $bundleDir $Marker) -Value $tag -Encoding ASCII

        $backupDir = $null
        if (Test-Path -LiteralPath $InstallRoot) {
            $backupDir = Join-Path $stageParent (".jakiri-old-" + [Guid]::NewGuid().ToString("N"))
            Move-Item -LiteralPath $InstallRoot -Destination $backupDir
        }
        try {
            Move-Item -LiteralPath $bundleDir -Destination $InstallRoot
        } catch {
            if ($backupDir -and (Test-Path -LiteralPath $backupDir)) {
                Move-Item -LiteralPath $backupDir -Destination $InstallRoot -ErrorAction SilentlyContinue
            }
            throw
        }
        if ($backupDir -and (Test-Path -LiteralPath $backupDir)) {
            Remove-Item -LiteralPath $backupDir -Recurse -Force -ErrorAction SilentlyContinue
        }

        $binDir = Join-Path $InstallRoot "bin"
        $jakiriBat = Join-Path $binDir "jakiri.bat"
        $installed = (& $jakiriBat --version | Out-String).Trim()
        if ($LASTEXITCODE -ne 0) {
            Fail "installed launcher failed to run: $jakiriBat --version"
        }

        $addedPath = Add-ToUserPath -Dir $binDir
        Write-Host "Installed $installed to $jakiriBat"
        if ($addedPath) {
            Write-Host "Added $binDir to your user PATH. Open a new terminal if another shell does not see jakiri yet."
        }
    } finally {
        if ($stageDir -and (Test-Path -LiteralPath $stageDir)) {
            Remove-Item -LiteralPath $stageDir -Recurse -Force -ErrorAction SilentlyContinue
        }
        Remove-Item -LiteralPath $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Main
