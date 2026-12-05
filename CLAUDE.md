# SmartCare: rules for Claude Code

Claude Code loads this file at the start of every session in this repository. These rules
apply to every task, on top of the task prompt. If a prompt contradicts them, ask before acting.

## 1. This laptop is low-power (Intel i3): work sequentially
- Never use subagents, background agents or parallel tasks. Do one thing at a time.
- Run one heavy command at a time: Maven, Docker builds, `docker compose up`, test suites.
  Never start two at once, and never leave one running in the background while doing
  something else.
- Maven: never use `-T` or parallel builds. While iterating, build only what you need
  (`mvn -pl <module> -am ...`); run the full `mvn verify` once before committing.
- Docker: build one image at a time. Stop the containers you started (`docker compose down`)
  as soon as a check is done. Never leave the stack running.
- Heavy end-to-end checks (full stack, release smoke, rollback) run in GitHub Actions, not on
  this laptop, unless I ask. In every report, say which checks ran locally and which only in CI.
- If a command is very slow or the machine runs out of memory, stop and tell me instead of
  retrying in a loop.

## 2. Git: one branch, no worktrees
- Work only in the main checkout, on one task branch created from an up-to-date `origin/main`
  (`git fetch origin` first). Do not create git worktrees.
- At the start of every task, run `git worktree list`. If anything besides the main checkout
  is listed, show it to me. For each extra worktree, check `git -C <path> status` and whether
  its branch is pushed, then remove it with `git worktree remove <path>` and run
  `git worktree prune`. Ask me before removing a worktree with uncommitted or unpushed work,
  and never use `--force` without asking.
- Never copy files between branches, and never copy a file from another branch over `main`.
  Use merge, rebase or cherry-pick.
- Never push to `main`, never force-push, never rewrite published history. Open pull requests
  as drafts; the team reviews and merges.
- Delete a local branch only once it is merged (`git branch -d`). Never use `-D` without asking.
- End every task report with the output of `git worktree list` (only the main checkout should
  appear) and `git status`.

## 3. Safety and honesty
- Never commit secrets, keys, certificates, `.env` files, `mlflow.db`, `mlruns/` or data dumps.
  Never print secret values in messages or logs.
- Never document something you did not run. Mark anything untested as `UNVERIFIED`.
- Leave historical files in `docs/prompts/` untouched; save each new prompt there as a new file.
- Stop at the end of each phase of a prompt and wait for my "continue".
