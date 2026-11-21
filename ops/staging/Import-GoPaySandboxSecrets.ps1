function Import-GoPaySandboxSecrets([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return }
    $resolved = [IO.Path]::GetFullPath($Path)
    $repository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..')) + [IO.Path]::DirectorySeparatorChar
    if ($resolved.StartsWith($repository, [StringComparison]::OrdinalIgnoreCase)) { throw 'Sandbox credentials must be outside the repository.' }
    $credentials = Import-Clixml -LiteralPath $resolved
    $names = @('TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET')
    if ($credentials -isnot [Collections.IDictionary] -or $credentials.Count -ne $names.Count) { throw 'Invalid protected Sandbox credential file.' }
    foreach ($name in $names) {
        $value = $credentials[$name]
        if ($value -isnot [Security.SecureString] -or $value.Length -eq 0) { throw 'Invalid protected Sandbox credential field.' }
    }
    foreach ($name in $names) {
        $value = $credentials[$name]
        $buffer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($value)
        try { [Environment]::SetEnvironmentVariable($name, [Runtime.InteropServices.Marshal]::PtrToStringBSTR($buffer), 'Process') }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($buffer); $value.Dispose() }
    }
}
