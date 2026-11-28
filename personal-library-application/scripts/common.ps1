# Shared helpers, dot-sourced by the other scripts. Never prints variable values.

# Names of the variables that may live at Windows user scope (a shell started before they were added lacks them).
$script:UserScopeVariables = @(
    'PL_ANTHROPIC_API_KEY', 'PL_OPENAI_API_KEY', 'PL_VOYAGE_API_KEY', 'PL_JEV_BASE_URL', 'PL_JEV_API_KEY'
)

function Import-UserScopeVariables {
    foreach ($name in $script:UserScopeVariables) {
        if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) {
            $value = [Environment]::GetEnvironmentVariable($name, 'User')
            if (-not [string]::IsNullOrEmpty($value)) {
                [Environment]::SetEnvironmentVariable($name, $value, 'Process')
                Write-Host "Loaded $name from the user-scope environment"
            }
        }
    }
}