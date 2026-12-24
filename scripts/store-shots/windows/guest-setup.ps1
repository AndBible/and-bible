# Prepares the logged-on console session of the Windows VM for Microsoft Store screenshots (windows-capture.sh).
# Runs through `windows-vm.sh gui-run` (the user's interactive session, not elevated): the system parameter calls below
# only reach the desktop the user sees from there. The elevated part (developer mode, WebView2 policy) runs over SSH first.
# - Registers the unpacked Store-identity MSIX from -Package (loose registration needs developer mode; the folder path
#   contains "\WindowsApps\" so the app treats itself as the Store build, as an installed MSIX does);
# - hides the mouse pointer (a transparent cursor for every pointer role), so captures need no retouch;
# - sets a solid magenta desktop: any magenta pixel in a capture means the app window does not cover the screen;
# - auto-hides the taskbar and restarts Explorer to apply it.
# Fire-and-forget: the driver learns the outcome from C:\abtest\setup-ok.txt (written as the very last step) or
# C:\abtest\setup-error.txt (the error text); both are removed at the start.
param([Parameter(Mandatory = $true)][string]$Package, [Parameter(Mandatory = $true)][string]$Cursor)
$ErrorActionPreference = 'Stop'
$ok = 'C:\abtest\setup-ok.txt'
$err = 'C:\abtest\setup-error.txt'
Remove-Item -Force -ErrorAction SilentlyContinue $ok, $err
try {
    Get-AppxPackage -Name SykerSoftware.AndBibleBibleStudy | Remove-AppxPackage
    Add-AppxPackage -Register (Join-Path $Package 'AppxManifest.xml')

    $cursors = 'HKCU:\Control Panel\Cursors'
    foreach ($role in 'Arrow', 'IBeam', 'Hand', 'AppStarting', 'Wait', 'SizeAll', 'SizeNS', 'SizeWE', 'SizeNWSE', 'SizeNESW', 'No', 'Help', 'UpArrow', 'Crosshair') {
        Set-ItemProperty $cursors $role $Cursor
    }
    Set-ItemProperty 'HKCU:\Control Panel\Desktop' Wallpaper ''
    Set-ItemProperty 'HKCU:\Control Panel\Colors' Background '255 0 255'
    $stuck = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\StuckRects3'
    $bytes = (Get-ItemProperty $stuck).Settings
    $bytes[8] = 3   # auto-hide
    Set-ItemProperty $stuck Settings $bytes

    Add-Type -Namespace AbShots -Name Native -MemberDefinition @'
[DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
public static extern bool SystemParametersInfo(uint action, uint param, string value, uint flags);
[DllImport("user32.dll", SetLastError = true)]
public static extern bool SetSysColors(int count, int[] elements, int[] colors);
'@
    $update = 3   # SPIF_UPDATEINIFILE | SPIF_SENDCHANGE
    [void][AbShots.Native]::SystemParametersInfo(0x57, 0, $null, $update)   # SPI_SETCURSORS: reload from the registry
    [void][AbShots.Native]::SystemParametersInfo(0x14, 0, '', $update)      # SPI_SETDESKWALLPAPER: none
    [void][AbShots.Native]::SetSysColors(1, @(1), @(0xFF00FF))              # COLOR_DESKTOP, 0x00BBGGRR
    Stop-Process -Name explorer -Force -ErrorAction SilentlyContinue   # (may be restarting already) Winlogon restarts the shell, which reads the taskbar setting
    Set-Content -Path $ok -Value 'setup done'   # the very last step
} catch {
    Set-Content -Path $err -Value (($_ | Out-String) + $_.ScriptStackTrace)
}
