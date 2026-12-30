# Standalone SDK build for Windows machines without a Gradle installation.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (!$sdk -or !$env:JAVA_HOME) { throw 'Set ANDROID_HOME and JAVA_HOME (JDK 17+).' }
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$tools = "$sdk\build-tools\35.0.0"
$api = "$sdk\platforms\android-35\android.jar"
function Invoke-BuildTool($exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "$exe failed ($LASTEXITCODE)" }
}
$out = Join-Path $PSScriptRoot 'build'
$work = Join-Path $out ([guid]::NewGuid().ToString())
New-Item -ItemType Directory -Path "$work\java","$work\classes","$work\dex" -Force | Out-Null
$jar = "$out\core-3.5.3.jar"
if (!(Test-Path $jar)) {
    Invoke-WebRequest -UseBasicParsing 'https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar' -OutFile $jar
}
if ((Get-FileHash $jar).Hash -ne '8D8064C1636FDAEF7189DD9055C7D59950A8940A12F2293956446EC3C109FD82') { throw 'Invalid ZXing jar' }
$markdown = @{
    'commonmark' = '679338E0B7FC15C02D275D598654B01A149893BC28A87992E90123C8D06AF25B'
    'commonmark-ext-gfm-tables' = 'B54DC332F931E6D07C2766144C087B08F3693677E368151A67020B4E95BB4B99'
}
$libs = @($jar)
foreach ($module in $markdown.Keys) {
    $file = "$module-0.24.0.jar"
    if (!(Test-Path "$out\$file")) {
        Invoke-WebRequest -UseBasicParsing "https://repo.maven.apache.org/maven2/org/commonmark/$module/0.24.0/$file" -OutFile "$out\$file"
    }
    if ((Get-FileHash "$out\$file").Hash -ne $markdown[$module]) { throw "Invalid $file" }
    $libs += "$out\$file"
}
$src = "$PSScriptRoot\app\src\main"
$manifest = (Get-Content "$src\AndroidManifest.xml" -Raw -Encoding UTF8).Replace('<manifest ', '<manifest package="dev.lightmao.remote" ')
[IO.File]::WriteAllText("$work\AndroidManifest.xml", $manifest)
Invoke-BuildTool "$tools\aapt2.exe" @('compile','--dir',"$src\res",'-o',"$work\resources.zip")
Invoke-BuildTool "$tools\aapt2.exe" @('link','-I',$api,'-A',"$src\assets",'--manifest',"$work\AndroidManifest.xml",'--min-sdk-version','26','--target-sdk-version','35','--version-code','7','--version-name','0.2.5','--java',"$work\java",'-o',"$work\raw.apk","$work\resources.zip")
$files = (Get-ChildItem "$src\java","$work\java" -Recurse -Filter '*.java').FullName
Invoke-BuildTool javac (@('-encoding','UTF-8','--release','17','-classpath',"$api;$($libs -join ';')",'-d',"$work\classes") + $files)
Invoke-BuildTool jar @('cf',"$work\app.jar",'-C',"$work\classes",'.')
Invoke-BuildTool java (@('-cp',"$tools\lib\d8.jar",'com.android.tools.r8.D8','--min-api','26','--lib',$api,'--output',"$work\dex","$work\app.jar") + $libs)
Invoke-BuildTool jar @('uf',"$work\raw.apk",'-C',"$work\dex",'classes.dex')
Invoke-BuildTool "$tools\zipalign.exe" @('-f','4',"$work\raw.apk","$work\aligned.apk")
$key = "$HOME\.android\debug.keystore"
if (!(Test-Path $key)) {
    New-Item -ItemType Directory -Force "$HOME\.android" | Out-Null
    Invoke-BuildTool keytool @('-genkeypair','-keystore',$key,'-storepass','android','-keypass','android','-alias','androiddebugkey','-keyalg','RSA','-validity','10000','-dname','CN=Android Debug,O=Android,C=US')
}
$apk = "$out\LightMao-Android-debug.apk"
Invoke-BuildTool java @('-jar',"$tools\lib\apksigner.jar",'sign','--ks',$key,'--ks-key-alias','androiddebugkey','--ks-pass','pass:android','--key-pass','pass:android','--out',$apk,"$work\aligned.apk")
Invoke-BuildTool java @('-jar',"$tools\lib\apksigner.jar",'verify','--verbose',$apk)
Write-Output $apk
