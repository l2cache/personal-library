#Requires -Version 7.0
# PreToolUse (Bash). A Bash command with a here-document over about 8,000 characters fails in this environment
# ("unexpected EOF while looking for matching quote"; 79 of 85 such failures in Steps 01-15 were over 8,000 characters,
# none of 1,110 under 6,000). Blocks it with a hint to use the Write tool. Registered for every session (lead included).
# Fail safe: any problem in this script allows the command.
try {
    $in = [Console]::In.ReadToEnd() | ConvertFrom-Json
    $cmd = [string]$in.tool_input.command
    if ($cmd.Length -gt 7000 -and $cmd -match '<<-?\s*[''"]?\w+[''"]?') {
        [Console]::Error.WriteLine("Blocked: this Bash command is $($cmd.Length) characters long and contains a here-document. Long here-documents (over about 8,000 characters) fail in this environment. Create or replace the file with the Write tool, patch it with the Edit tool, and keep Bash commands short.")
        exit 2
    }
}
catch { }
exit 0
