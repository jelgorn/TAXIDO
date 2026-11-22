[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'This credential setup requires Windows DPAPI.' }
$directory = Join-Path $env:LOCALAPPDATA 'TAXIDO/GoPaySandbox'
$path = Join-Path $directory 'credentials.clixml'
if (Test-Path -LiteralPath $path) { throw 'The Sandbox credential file already exists; it was not overwritten.' }
$null = New-Item -ItemType Directory -Path $directory -Force
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$acl = [Security.AccessControl.DirectorySecurity]::new()
$acl.SetOwner($identity.User)
$acl.SetAccessRuleProtection($true, $false)
foreach ($principal in $identity.User, [Security.Principal.SecurityIdentifier]::new('S-1-5-18')) {
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($principal, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
}
Set-Acl -LiteralPath $directory -AclObject $acl
$credentials = [ordered]@{}
try {
    foreach ($name in 'TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET') {
        $credentials[$name] = Read-Host -Prompt $name -AsSecureString
        if ($credentials[$name].Length -eq 0) { throw 'All three Sandbox credentials are required.' }
    }
    # Export-Clixml encrypts SecureString values with the current Windows user's DPAPI key.
    Export-Clixml -InputObject $credentials -LiteralPath $path -Depth 3
    Write-Output "Sandbox credentials saved securely: $path"
} finally {
    foreach ($value in $credentials.Values) { $value.Dispose() }
}
