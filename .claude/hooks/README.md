# Hook scripts

Tests for all of them: `pwsh -NoProfile -File .claude\hooks\test-hooks.ps1` (exit code = number of failed cases). When a
hook blocks ordinary work, add the command as a case there before changing the script.

| Script | Wired in | Does |
|---|---|---|
| `block-large-heredoc.ps1` | `.claude/settings.json` (PreToolUse, Bash) | blocks Bash here-documents too long for the shell |
| `docs-lint.ps1` | `.claude/settings.json` (PostToolUse, Write/Edit) | flags plan-hinting wording (future work, step references, TODOs) just written to `documentation/` |
| `real-stack-guard.ps1` | step-developer, step-reviewer | see below |
| `reviewer-readonly.ps1` | step-reviewer (PreToolUse) | blocks git commands that change the tree or history and file-changing commands that name the repository |
| `subagent-exit-check.ps1` | step-developer, step-reviewer (Stop, runs as SubagentStop) | see below |

The step agents' hooks are wired in the "hooks:" frontmatter of `D:\projects\PERSONAL-LIBRARY\.claude\agents\step-developer.md`
and `step-reviewer.md` (project home, see `CLAUDE.md`). These scripts do nothing without `agent_id` in the hook input,
so the lead's own session is never affected.

## real-stack-guard.ps1 (PreToolUse, Bash/PowerShell)

Keeps subagents off the lead's real stack. It judges only what a command runs: the command word of each simple
command (after newline, `;`, `&&`, `||`, `|`, `&`, `{`, `}`, the call operator `&`, `.`), the script of
`pwsh -File x` / `pwsh x.ps1` / `bash x.sh`, and recursively the string of `pwsh -Command`, `bash -c`, `cmd /c` and
`Invoke-Expression`. Arguments of other commands (grep, rg, Select-String, git grep, cat, Get-Content, python -c, ...),
quoted text and heredoc or here-string bodies are data and never match. Blocked runs:

- `up.ps1`; `recreate.ps1` without `-E2e -Instance <name>`; `e2e.ps1` without `-Instance <name>`;
- `docker compose` / `docker-compose` that changes something (any verb but ps, logs, config, ls, images, port, top,
  events, version) without `-p pl-e2e-<name>`, `-f` forms included;
- docker rm, stop, kill, restart, start, exec, ... on `personal-library-*` or a computed list (`$(...)`); any prune;
  volume or network rm on `personal-library-*`;
- psql and other commands connecting to port 55432;
- curl, wget, Invoke-RestMethod, Invoke-WebRequest, httpie with a write method or a body to localhost/127.0.0.1:8080;
- `gradlew liveTest`;
- reading user-scope variables (`GetEnvironmentVariable('PL_*_API_KEY','User')`, `GetEnvironmentVariables('User')`),
  except as a search pattern.

A script that itself calls `up.ps1` is not caught. Any error in the script allows the command.

## subagent-exit-check.ps1 (Stop)

Keeps an agent working once when it is about to hand back with its own work unfinished. It reads the agent's own
transcript (`agent_transcript_path`, else `<session>\subagents\agent-<agent_id>.jsonl` next to `transcript_path`) and
judges only that agent's work, so parallel agents never answer for each other:

- background shell commands it started that have no completion notice and were not stopped with TaskStop (Monitor
  watchers are never counted);
- uncommitted changes to files it wrote with Write/Edit (developer: also files named in its shell commands), in the git
  repositories those files and its cwd belong to (its worktree). Without a readable transcript: the whole `git status`
  of the cwd repository;
- e2e instances it started (`e2e.ps1`, `recreate.ps1`, `pl.ps1 e2e` with `-Instance <name>`, or
  `docker compose -p pl-e2e-<name> up`) that still have `pl-e2e-<name>-*` containers or an
  `personal-library-data\e2e-instances\<name>` folder.

It fires at most once per agent_id (a marker in `%TEMP%\pl-exit-check`), so a deliberate "incomplete, stopped"
hand-back goes through on the second stop. Commit subjects are not checked: the lead dictates them.
