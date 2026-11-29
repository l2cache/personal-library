# On trial for Step 16 (decide after its review)

Three hook scripts run only for the step agents, wired in the frontmatter of the agent files in the project home
(`D:\projects\PERSONAL-LIBRARY\.claude\agents\step-developer.md`, `step-reviewer.md`, block "hooks:" marked TRIAL).
The lead's own session is never affected: the scripts do nothing without `agent_id` in the hook input, which only a
subagent has.

| Hook | Agent | Does |
|---|---|---|
| `hooks/real-stack-guard.ps1` (PreToolUse, Bash/PowerShell) | developer, reviewer | blocks `up.ps1`, `recreate.ps1` without `-E2e -Instance`, `e2e.ps1` without `-Instance`, `docker compose` without `-p pl-e2e-<name>`, docker commands on `personal-library-*` containers or volumes, port 55432, non-GET HTTP to 8080, `liveTest`, reading user-scope API keys |
| `hooks/reviewer-readonly.ps1` (PreToolUse, Bash/PowerShell) | reviewer | blocks git commands that change the tree or history and file-changing commands that name the repository |
| `hooks/subagent-exit-check.ps1` (Stop, runs as SubagentStop) | developer, reviewer | keeps the agent working once if background tasks run, `git status` is dirty, `pl-e2e-*` containers or `e2e-instances\*` folders remain, or (developer) the last subject is not `Step NN: ` |

## How to tell whether it helped

- In the Step 16 transcripts (`~\.claude\projects\D--projects-PERSONAL-LIBRARY\<session>\subagents\agent-*.jsonl`) search
  for `Blocked by real-stack-guard`, `Blocked (the reviewer is read-only` and `Exit check before hand-back`.
- Helped: a block or exit check caught a real slip (leftover stack or folder, early hand-back, dirty tree, wrong
  subject), and the agent fixed it.
- Hurt: a false block of ordinary work (the message names the command), or an agent that tried to work around a block.
  Add the command as a case to `hooks/test-hooks.ps1`, fix the script, or end the trial.
- Neutral (nothing fired, no false block): keep it as insurance, or end it to save the hook calls.

## How to remove

1. Delete the "hooks:" block (and the TRIAL comment line above it) from both agent files in
   `D:\projects\PERSONAL-LIBRARY\.claude\agents\`. Agent files are picked up without a restart.
2. Optionally delete the three scripts, their sections in `hooks/test-hooks.ps1` and this file, and commit.

Keeping them: delete the TRIAL comments in the agent files and in the three scripts, and this file.
