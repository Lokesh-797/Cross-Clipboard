# Cross-Clipboard — Agent Instructions

## Standing workflow (MUST follow on every new task)

1. **Sync first.** Before doing any work, open a terminal in this repo
   (`C:\Users\Lokes\Cross-Clipboard`) and run:

   ```bash
   git status
   git pull
   ```

2. **Stop on trouble.** If `git status` shows unexpected local changes, or `git pull`
   reports a conflict or any error, STOP immediately and tell the user (Lokesh) before
   touching anything.

3. **Do the task** only after the sync is clean.

4. **Update the changelog.** After the task is done, add an entry at the top of
   `CHANGELOG.md` (newest first, matching the existing date-heading + `### Added /
   ### Fixed / ### Improved / ### Tests` style, with file links). Then commit and
   push the change.

## Project notes

- Repository: `https://github.com/Lokesh-797/Cross-Clipboard`
- Default working branch: `oneui-keyboard`
- User's preferred chat language: Hinglish (Hindi written in Latin script).
- Android app lives under `app/`, Windows tray app in `windows/crossclip.py`,
  protocol core in `SyncCore.java`, tests in `tests/run.sh`.
