[CmdletBinding()]
param(
    [string]$Compiler = 'ISCC.exe',
    [string]$PublicOAuthFile = (Join-Path $PSScriptRoot '..\..\.env'),
    [switch]$Offline,
    [switch]$KeepTestImage
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME)) { throw 'Configura JAVA_HOME con un JDK 21 para Windows x64.' }
$jpackage = Join-Path $env:JAVA_HOME 'bin\jpackage.exe'
$jlink = Join-Path $env:JAVA_HOME 'bin\jlink.exe'
if (-not (Test-Path -LiteralPath $jpackage -PathType Leaf)) { throw 'JAVA_HOME debe apuntar al JDK 21.' }
$javaVersion = & $jpackage --version
if ($LASTEXITCODE -ne 0 -or $javaVersion -notmatch '^21(?:\.|$)') { throw 'El instalador requiere JDK 21.' }
if (-not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'jmods\java.base.jmod'))) { throw 'El JDK debe incluir los JMOD.' }
if (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'jmods\javafx.base.jmod')) {
    throw 'Usa un JDK sin JavaFX preinstalado. La aplicación incluye los módulos de JavaFX de Gradle.'
}
$jdkRelease = Get-Content -LiteralPath (Join-Path $env:JAVA_HOME 'release')
if (-not ($jdkRelease -match '^OS_ARCH="(?:amd64|x86_64)"$')) { throw 'Usa un JDK de Windows x64 para este instalador.' }
$compilerCommand = Get-Command $Compiler -CommandType Application
$registration = [ordered]@{}
$desktopFields = @('GOOGLE_CLIENT_ID','GOOGLE_REDIRECT_PORT',
                   'MICROSOFT_CLIENT_ID','MICROSOFT_REDIRECT_PORT','IMAGE_PROXY_URL')
if ($PublicOAuthFile) {
    $oauthSource = (Resolve-Path -LiteralPath $PublicOAuthFile).Path
    foreach ($line in [IO.File]::ReadLines($oauthSource)) {
        if ($line -match '^\s*([A-Z_]+)\s*=\s*(?:"([^"]*)"|''([^'']*)''|([^#]*?))\s*(?:#.*)?$' -and
            $desktopFields -ccontains $Matches[1]) {
            $value = (-join @($Matches[2], $Matches[3], $Matches[4])).Trim()
            if ($value) { $registration[$Matches[1]] = $value }
        }
    }
}
if (-not $registration.GOOGLE_CLIENT_ID -or -not $registration.MICROSOFT_CLIENT_ID) {
    throw 'Faltan los identificadores públicos OAuth de escritorio.'
}
$expectedProxy = 'https://evermail-images-juanp-hjeyfehagffreba3.mexicocentral-01.azurewebsites.net/api/image'
if ($registration.IMAGE_PROXY_URL -cne $expectedProxy) {
    throw 'La URL debe coincidir con el proxy HTTPS autorizado, sin parámetros ni claves.'
}
$registration['PROXY_AUTH'] = 'oidc'
if ($registration.GOOGLE_CLIENT_ID -and $registration.GOOGLE_CLIENT_ID -notmatch '^[a-z0-9_-]+\.apps\.googleusercontent\.com$') {
    throw 'El ID de Google debe ser de tipo Desktop app.'
}
if ($registration.MICROSOFT_CLIENT_ID -and
    $registration.MICROSOFT_CLIENT_ID -notmatch '^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$') {
    throw 'El ID de aplicación de Microsoft debe ser un UUID de un registro para cliente público.'
}
foreach ($portName in 'GOOGLE_REDIRECT_PORT','MICROSOFT_REDIRECT_PORT') {
    if ($registration[$portName]) {
        $port = 0
        if (![int]::TryParse($registration[$portName], [ref]$port) -or $port -lt 1024 -or $port -gt 65535) {
            throw "El puerto OAuth de $portName no es válido."
        }
        $registration[$portName] = [string]$port
    }
}

Push-Location $repo
try {
    $gradleArgs = @('installDist')
    if ($Offline) { $gradleArgs += '--offline' }
    & .\gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'Gradle no pudo preparar la distribución.' }

    $libraries = (Resolve-Path 'build\install\evermail\lib').Path
    $appJar = @(Get-ChildItem -LiteralPath $libraries -File | Where-Object Name -Match '^evermail-\d+\.\d+\.\d+\.jar$')
    if ($appJar.Count -ne 1) { throw 'No se pudo determinar la versión de Evermail.' }
    $version = $appJar[0].BaseName.Substring('evermail-'.Length)
    $staging = Join-Path $repo ('build\installer-' + [guid]::NewGuid())
    $runtime = Join-Path $staging 'runtime'
    $imageDir = Join-Path $staging 'image'
    $icon = Join-Path $repo 'src\main\resources\com\juanpablo\evermail\images\Icono_Evermail.ico'
    $output = Join-Path $repo 'instaladores'
    New-Item -ItemType Directory -Path $staging -Force | Out-Null

    try {
        # Keep third-party modules on the module path. Several dependencies are automatic modules.
        & $jlink --add-modules 'java.se,jdk.accessibility,jdk.charsets,jdk.crypto.ec,jdk.httpserver,jdk.jsobject,jdk.unsupported,jdk.xml.dom,jdk.zipfs' `
            --strip-debug --compress=2 --no-header-files --no-man-pages --output $runtime
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo construir el runtime de Java.' }
        $cleanup = Join-Path $staging 'cleanup.properties'
        Set-Content -LiteralPath $cleanup -Encoding Ascii `
            -Value 'module=com.juanpablo.evermail/com.juanpablo.evermail.install.WindowsInstallation'
        & $jpackage --type app-image --name Evermail --app-version $version --dest $imageDir `
            --icon $icon --module-path $libraries --runtime-image $runtime `
            --module 'com.juanpablo.evermail/com.juanpablo.evermail.App' `
            --add-launcher "EvermailCleanup=$cleanup"
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo construir Evermail.exe.' }
        $imageModules = Join-Path $imageDir 'Evermail\app\mods'
        # Install updates over the same filename so JPMS cannot see two Evermail modules.
        Rename-Item -LiteralPath (Join-Path $imageModules $appJar[0].Name) -NewName 'evermail.jar'
        # Generate this file only from public IDs, loopback ports and the pinned HTTPS endpoint, even if given a full .env.
        $metadata = @($registration.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" })
        Set-Content -LiteralPath (Join-Path $imageDir 'Evermail\app\desktop-oauth.properties') -Encoding Ascii -Value ($metadata -join "`n")

        # Reject operator settings accidentally pasted into the development template.
        foreach ($line in [IO.File]::ReadLines((Join-Path $repo '.env.example'))) {
            if ($line -match '^\s*(?:#|$)' -or $line -ceq "IMAGE_PROXY_URL=$expectedProxy" -or
                    $line -match '^[A-Z_]+=$' -or $line -match '^MICROSOFT_REDIRECT_PORT=[0-9]{4,5}$') { continue }
            throw 'La plantilla .env.example contiene valores inesperados. No se incluirá en el instalador.'
        }
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $appArchive = [IO.Compression.ZipFile]::OpenRead((Join-Path $imageModules 'evermail.jar'))
        try {
            foreach ($entry in $appArchive.Entries) {
                if ($entry.Name -in @('.env','.env.local','provider-settings.dat','local.settings.json','evermail.db')) {
                    throw 'El JAR contiene archivos privados.'
                }
            }
        } finally { $appArchive.Dispose() }
        $unexpected = Get-ChildItem -LiteralPath (Join-Path $imageDir 'Evermail') -Recurse -Force -File |
            Where-Object { $_.Name -in @('.env','provider-settings.dat','local.settings.json','evermail.db') }
        if ($unexpected) { throw 'La imagen contiene archivos privados.' }
        $packagedJava = Join-Path $imageDir 'Evermail\runtime\bin\java.exe'
        & $packagedJava --module-path $imageModules `
            --add-modules com.juanpablo.evermail --validate-modules
        if ($LASTEXITCODE -ne 0) { throw 'El runtime empaquetado no puede resolver los módulos de Evermail.' }

        $probe = Join-Path $staging 'probe'
        & (Join-Path $env:JAVA_HOME 'bin\javac.exe') --release 21 -proc:none -classpath (Join-Path $imageModules '*') `
            -d $probe (Join-Path $PSScriptRoot 'VerifyPublicProfile.java')
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo compilar la prueba de instalación.' }
        & $packagedJava --module-path $imageModules --patch-module "com.juanpablo.evermail=$probe" `
            --module 'com.juanpablo.evermail/com.juanpablo.evermail.config.VerifyPublicProfile' $staging $expectedProxy
        if ($LASTEXITCODE -ne 0) { throw 'Falló la prueba del perfil limpio o la desinstalación.' }
        if ($KeepTestImage) {
            $testImage = Join-Path $repo ('build\smoke-image-' + [guid]::NewGuid())
            Copy-Item -LiteralPath (Join-Path $imageDir 'Evermail') -Destination $testImage -Recurse
            Write-Output "Smoke image: $testImage"
        }

        & $compilerCommand.Source "/DAppVersion=$version" "/DAppImage=$imageDir\Evermail" `
            "/O$staging" (Join-Path $PSScriptRoot 'Evermail.iss')
        if ($LASTEXITCODE -ne 0) { throw 'Inno Setup no pudo generar el instalador.' }
        $filename = "Evermail-$version-windows-x64.exe"
        New-Item -ItemType Directory -Path $output -Force | Out-Null
        if (Test-Path -LiteralPath (Join-Path $output $filename)) {
            throw 'Ya existe un instalador para esa versión. Usa una versión nueva para conservarlo.'
        }
        Move-Item -LiteralPath (Join-Path $staging $filename) -Destination (Join-Path $output $filename)
        Get-Item -LiteralPath (Join-Path $output $filename)
    } finally {
        $actualStaging = (Resolve-Path -LiteralPath $staging).Path
        if ([IO.Path]::GetDirectoryName($actualStaging) -eq (Join-Path $repo 'build') -and
            [IO.Path]::GetFileName($actualStaging) -match '^installer-[0-9a-f-]{36}$') {
            Remove-Item -LiteralPath $actualStaging -Recurse -Force
        }
    }
} finally {
    Pop-Location
}
