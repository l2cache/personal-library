## Shell facts for this machine

Windows 11, PowerShell 7 is the primary shell, the Bash tool is Git Bash.

- Create and change files with the Write and Edit tools, not with shell here-documents: a Bash here-document over about
  8,000 characters fails ("unexpected EOF while looking for matching quote"), and a hook blocks the long ones.
- A foreground tool call is limited to 10 minutes and defaults to 2: give builds an explicit timeout of 600000 ms. The
  verification jobs (`pl-verify` skill, `.claude/skills/pl-verify/scripts/pl.ps1`) fit in one foreground call each, so
  run them in the foreground. `sleep N` / `Start-Sleep N` as a wait is blocked by the harness; to wait for a condition
  use the Monitor tool with an `until` loop and always pass `description`.
- PowerShell has no `tail`, `head`, `grep` or `sed`: use `Select-Object -Last N`, `Select-String`, or the Bash tool.
- `cd` does not carry over between tool calls in a subagent: use absolute paths.
- Output discipline: never print a whole build or test log. `pl.ps1` prints a summary and keeps the log in
  `%TEMP%\pl-verify`; read logs and large files with offset/limit or `Select-String`.
- Git prints "LF will be replaced by CRLF" on add and commit (`core.autocrlf=true`); harmless, ignore it.
