#!/usr/bin/env bash
# Tests for scripts/secret-scan.sh and scripts/hooks/*.
#
# Everything runs in isolated temporary Git repositories with local bare remotes (no network).
# Secrets are random placeholders in the project test format (fvs_test_<32 hex>); no real or realistic
# credentials are used. The real repository's Git configuration is never changed.
#
# Required environment:
#   FVS_TEST_BETTERLEAKS         path to a Betterleaks 1.10.1 binary that passed the ADR-0001 gates
#   FVS_TEST_BETTERLEAKS_SHA256  its SHA-256; must equal the value pinned in scripts/secret-scan.sh
# Recommended on macOS: run the whole file without network, e.g.
#   sandbox-exec -p '(version 1)(allow default)(deny network*)' bash scripts/tests/test_secret_scan.sh

set -u

repo_src=$(cd "$(dirname "$0")/../.." && pwd -P) || exit 2
: "${FVS_TEST_BETTERLEAKS:?set FVS_TEST_BETTERLEAKS}"
: "${FVS_TEST_BETTERLEAKS_SHA256:?set FVS_TEST_BETTERLEAKS_SHA256}"

hash_of() {
  local out
  if command -v sha256sum >/dev/null 2>&1; then out=$(sha256sum "$1") || return 1
  else out=$(shasum -a 256 "$1") || return 1; fi
  printf '%s' "${out%% *}"
}

[ "$(hash_of "$FVS_TEST_BETTERLEAKS")" = "$FVS_TEST_BETTERLEAKS_SHA256" ] || { echo "ABORT: test binary hash mismatch"; exit 2; }
PIN="$FVS_TEST_BETTERLEAKS_SHA256"
[ "$(grep -c "\"$PIN\"" "$repo_src/scripts/secret-scan.sh")" = 1 ] \
  || { echo "ABORT: test binary SHA-256 is not pinned in scripts/secret-scan.sh for any platform"; exit 2; }
case "$(uname -s)" in MINGW*|MSYS*) exe=".exe" ;; *) exe="" ;; esac

base="${TMPDIR:-/tmp}"; base="${base%/}"
T=$(mktemp -d "$base/fvs-secret-scan-test.XXXXXX") || exit 2
cleanup() { case "$T" in "$base"/fvs-secret-scan-test.*) rm -rf -- "$T" ;; esac; }
trap cleanup EXIT

pass=0; failed=0; outputs="$T/outputs"; mkdir -p "$outputs"
check() { # name expected actual
  if [ "$2" = "$3" ]; then pass=$((pass + 1)); echo "ok   $1 (got $3)"
  else failed=$((failed + 1)); echo "FAIL $1: expected $2, got $3"; fi
}

# 0. line endings and executable mode of the scripts in this checkout (Windows: core.autocrlf=true)
for f in scripts/secret-scan.sh scripts/install-betterleaks.sh scripts/hooks/pre-commit scripts/hooks/pre-push \
         scripts/tests/test_secret_scan.sh scripts/tests/test_install_betterleaks.sh; do
  check "$f: eol attribute" lf "$(git -C "$repo_src" check-attr eol -- "$f" | sed 's/.*: eol: //')"
  check "$f: no CR in working tree" 0 "$(tr -cd '\r' < "$repo_src/$f" | wc -c | tr -d ' ')"
  check "$f: index mode" 100755 "$(git -C "$repo_src" ls-files -s -- "$f" | cut -d' ' -f1)"
done

# Isolate Git from the user's global and system configuration.
export HOME="$T/home" XDG_CONFIG_HOME="$T/home/.config" GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL="$T/home/.gitconfig"
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@invalid GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@invalid
mkdir -p "$HOME" && : > "$GIT_CONFIG_GLOBAL"

mkdir -p "$T/bin"
cp "$FVS_TEST_BETTERLEAKS" "$T/bin/betterleaks$exe" && chmod 755 "$T/bin/betterleaks$exe"
export BETTERLEAKS_BIN="$T/bin/betterleaks$exe"

secret() { printf 'fvs_test_%s' "$(openssl rand -hex 16)"; }
SECRETS="$T/secrets"; : > "$SECRETS"
new_secret() { local s; s=$(secret); printf '%s\n' "$s" >> "$SECRETS"; printf '%s' "$s"; }

new_repo() { # creates a repository with the scan files committed
  local r="$T/repo-$1"
  git init -q "$r" || exit 2
  mkdir -p "$r/scripts/hooks"
  cp "$repo_src/.betterleaks.toml" "$r/"
  cp "$repo_src/scripts/secret-scan.sh" "$r/scripts/"
  cp "$repo_src/scripts/hooks/pre-commit" "$repo_src/scripts/hooks/pre-push" "$r/scripts/hooks/"
  echo "clean" > "$r/README.md"
  git -C "$r" add -A && git -C "$r" commit -q -m init || exit 2
  printf '%s' "$r"
}
scan() { # repo mode [args...]; prints exit code, saves output
  local r="$1" m="$2"; shift 2
  (cd "$r" && ./scripts/secret-scan.sh "$m" "$@") > "$outputs/$(basename "$r")-$m-$RANDOM.log" 2>&1
  echo $?
}
scan_pinned() { # hash repo mode: scan with a copy of the script whose pinned value is replaced by hash
  local h="$1" r="$2" m="$3"
  sed "s/\"$PIN\"/\"$h\"/" "$r/scripts/secret-scan.sh" > "$T/secret-scan-pinned.sh" && chmod 755 "$T/secret-scan-pinned.sh"
  [ "$(grep -c "\"$h\"" "$T/secret-scan-pinned.sh")" = 1 ] || { echo 99; return; }
  (cd "$r" && "$T/secret-scan-pinned.sh" "$m") > "$outputs/pinned-$m-$RANDOM.log" 2>&1
  echo $?
}

# 1. clean change passes
r=$(new_repo clean); echo "more clean text" >> "$r/README.md"; git -C "$r" add README.md
check "clean staged change" 0 "$(scan "$r" staged)"
check "clean history" 0 "$(scan "$r" history)"

# 2. staged placeholder secret is detected
r=$(new_repo staged); echo "token=$(new_secret)" > "$r/config.txt"; git -C "$r" add config.txt
check "staged secret detected" 3 "$(scan "$r" staged)"

# 3. unstaged and untracked secrets are not part of the staged scan
r=$(new_repo unstaged); echo "token=$(new_secret)" >> "$r/README.md"; echo "token=$(new_secret)" > "$r/untracked.txt"
echo "clean" > "$r/ok.txt"; git -C "$r" add ok.txt
check "unstaged/untracked secret ignored by staged scan" 0 "$(scan "$r" staged)"

# 4. deleted secret remains detectable in history
r=$(new_repo deleted); echo "token=$(new_secret)" > "$r/old.txt"
git -C "$r" add old.txt && git -C "$r" commit -q --no-verify -m add && git -C "$r" rm -q old.txt && git -C "$r" commit -q -m remove
check "deleted secret: staged scan" 0 "$(scan "$r" staged)"
check "deleted secret: history scan" 3 "$(scan "$r" history)"

# 4b. secret that appears only in a merge conflict resolution (evil merge)
r=$(new_repo merge); trunk=$(git -C "$r" symbolic-ref --short HEAD)
echo "base" > "$r/f.txt"; git -C "$r" add f.txt && git -C "$r" commit -q -m base
git -C "$r" switch -q -c side && echo "side" > "$r/f.txt" && git -C "$r" commit -q -am side
git -C "$r" switch -q "$trunk" && echo "trunk" > "$r/f.txt" && git -C "$r" commit -q -am trunk
git -C "$r" merge -q side > /dev/null 2>&1
echo "token=$(new_secret)" > "$r/f.txt"; git -C "$r" add f.txt
check "merge resolution: staged scan" 3 "$(scan "$r" staged)"
git -C "$r" commit -q --no-edit --no-verify
check "merge commit has two parents" 3 "$(git -C "$r" rev-list --parents -n 1 HEAD | wc -w | tr -d ' ')"
check "merge resolution: history scan" 3 "$(scan "$r" history)"

# 5. missing configuration
r=$(new_repo noconfig); git -C "$r" rm -q .betterleaks.toml && git -C "$r" commit -q -m rm
check "missing config" 2 "$(scan "$r" history)"

# 6. binary location and pinned SHA-256
r=$(new_repo binary)
check "missing binary" 2 "$(BETTERLEAKS_BIN="$T/none/betterleaks$exe" scan "$r" history)"
mkstub() { # dir script; writes a stub binary and a matching sibling hash file
  mkdir -p "$T/$1"; printf '%s\n' "$2" > "$T/$1/betterleaks"; chmod 755 "$T/$1/betterleaks"
  hash_of "$T/$1/betterleaks" > "$T/$1/betterleaks.sha256"
}
mkstub stub-ok '#!/bin/sh
[ "$1" = version ] && { echo 1.10.1; exit 0; }
exit 0'
check "unpinned binary rejected" 2 "$(BETTERLEAKS_BIN="$T/stub-ok/betterleaks" scan "$r" history)"
check "sibling hash file is not trusted" yes "$([ -f "$T/stub-ok/betterleaks.sha256" ] && echo yes)"
check "default path uses platform file name" 2 "$(unset BETTERLEAKS_BIN; XDG_CACHE_HOME="$T/nocache" scan "$r" history)"
check "default path error names betterleaks$exe" 1 "$(grep -c "nocache/fvs-tools/betterleaks-1.10.1/betterleaks$exe (" "$(ls -t "$outputs"/repo-binary-history-*.log | head -n 1)")"
mock_uname() { # dir system machine
  mkdir -p "$T/$1"
  printf '#!/bin/sh\ncase "$1" in -s) echo %s ;; -m) echo %s ;; *) exit 1 ;; esac\n' "$2" "$3" > "$T/$1/uname"
  chmod 755 "$T/$1/uname"
}
last_log() { ls -t "$outputs"/repo-binary-history-*.log | head -n 1; }
# The stub never matches a pinned value, so these hold on every host (including Linux CI).
mock_uname mock-linux Linux x86_64
check "linux_x64 binary not matching the pinned value rejected" 2 \
  "$(BETTERLEAKS_BIN="$T/stub-ok/betterleaks" PATH="$T/mock-linux:$PATH" scan "$r" history)"
check "linux_x64 rejection reason is the pinned value" 1 "$(grep -c "does not match the pinned value for linux_x64" "$(last_log)")"
mock_uname mock-unsupported FreeBSD amd64
check "unsupported platform rejected" 2 \
  "$(BETTERLEAKS_BIN="$T/stub-ok/betterleaks" PATH="$T/mock-unsupported:$PATH" scan "$r" history)"
check "unsupported platform rejection reason" 1 "$(grep -c "unsupported platform: FreeBSD/amd64" "$(last_log)")"

# 7. scanner process failure and version output (stub binaries pinned in a test copy of the script)
mkstub stub-fail '#!/bin/sh
[ "$1" = version ] && { echo 1.10.1; exit 0; }
exit 1'
mkstub stub-crash '#!/bin/sh
[ "$1" = version ] && { echo 1.10.1; exit 0; }
kill -9 $$'
mkstub stub-version '#!/bin/sh
[ "$1" = version ] && { echo 9.9.9; exit 0; }
exit 0'
mkstub stub-crlf '#!/bin/sh
[ "$1" = version ] && { printf "1.10.1\r\n"; exit 0; }
exit 0'
stub_scan() { BETTERLEAKS_BIN="$T/$1/betterleaks" scan_pinned "$(hash_of "$T/$1/betterleaks")" "$r" history; }
check "pinned stub passes (control)" 0 "$(stub_scan stub-ok)"
check "scanner exits 1 (error, not leak)" 2 "$(stub_scan stub-fail)"
check "scanner killed" 2 "$(stub_scan stub-crash)"
check "unexpected version" 2 "$(stub_scan stub-version)"
check "version output with CRLF accepted" 0 "$(stub_scan stub-crlf)"
check "bad argument" 2 "$(scan "$r" everything)"

# 8. --rev validation
check "--rev with staged rejected" 2 "$(scan "$r" staged --rev "$(git -C "$r" rev-parse HEAD)")"
check "--rev malformed SHA rejected" 2 "$(scan "$r" history --rev 'HEAD;x')"
check "--rev unknown commit rejected" 2 "$(scan "$r" history --rev "$(printf '%040d' 1)")"
check "--rev missing value rejected" 2 "$(scan "$r" history --rev)"

# 9. hook blocks commit; bypass with --no-verify; full-history scan (as in CI) still detects
r=$(new_repo hook); git -C "$r" config --local core.hooksPath scripts/hooks
echo "token=$(new_secret)" > "$r/leak.txt"; git -C "$r" add leak.txt
git -C "$r" commit -q -m leak > "$outputs/hook-commit.log" 2>&1; check "pre-commit hook blocks commit" 1 "$?"
git -C "$r" commit -q --no-verify -m bypass > "$outputs/hook-bypass.log" 2>&1; check "hook bypassed with --no-verify" 0 "$?"
check "bypassed commit found by history scan" 3 "$(scan "$r" history)"
git init -q --bare "$T/remote.git" || exit 2
git -C "$r" push -q "$T/remote.git" HEAD:refs/heads/main > "$outputs/hook-push.log" 2>&1; check "pre-push hook blocks push" 1 "$?"
check "blocked push left remote empty" 0 "$(git -C "$T/remote.git" for-each-ref | wc -l | tr -d ' ')"
r=$(new_repo hookclean); git -C "$r" config --local core.hooksPath scripts/hooks
echo "fine" > "$r/ok.txt"; git -C "$r" add ok.txt
git -C "$r" commit -q -m ok > "$outputs/hook-clean.log" 2>&1; check "pre-commit hook allows clean commit" 0 "$?"

# 10. pre-push scans the pushed commits, not only commits reachable from local refs
r=$(new_repo push); git -C "$r" config --local core.hooksPath scripts/hooks
echo "token=$(new_secret)" > "$r/leak.txt"; git -C "$r" add leak.txt && git -C "$r" commit -q --no-verify -m leak
leak_sha=$(git -C "$r" rev-parse HEAD); git -C "$r" reset -q --hard HEAD~1
check "unreachable commit not covered by ref-only history scan" 0 "$(scan "$r" history)"
check "history scan with --rev detects it" 3 "$(scan "$r" history --rev "$leak_sha")"
R="$T/remote-push.git"; git init -q --bare "$R" || exit 2
push() { git -C "$r" push -q "$R" "$@" > "$outputs/push-$RANDOM.log" 2>&1; echo $?; }
remote_has() { git -C "$R" rev-parse -q --verify "$1" > /dev/null && echo yes || echo no; }
check "clean push of new ref allowed" 0 "$(push HEAD:refs/heads/main)"
check "push of unreachable secret commit blocked" 1 "$(push "$leak_sha:refs/heads/leak")"
check "blocked ref not created" no "$(remote_has refs/heads/leak)"
check "multi-ref push with one secret commit blocked" 1 "$(push HEAD:refs/heads/ok "$leak_sha:refs/heads/leak2")"
check "multi-ref: clean ref not created either" no "$(remote_has refs/heads/ok)"
git -C "$r" tag -a -m clean v-clean HEAD
check "clean annotated tag push allowed" 0 "$(push refs/tags/v-clean)"
check "tag pointing at secret commit blocked" 1 "$(push "$leak_sha:refs/tags/v-leak")"
check "branch deletion allowed" 0 "$(push :refs/heads/main)"
hook() { (cd "$r" && printf "$1" | ./scripts/hooks/pre-push origin "$R") > "$outputs/hook-input-$RANDOM.log" 2>&1; echo $?; }
z=$(printf '%040d' 0); h=$(git -C "$r" rev-parse HEAD)
check "empty input: history scan only" 0 "$(hook '')"
check "garbage input blocked" 1 "$(hook 'garbage\n')"
check "non-hex local SHA blocked" 1 "$(hook "refs/heads/x zzzz refs/heads/x $z\n")"
check "extra field blocked" 1 "$(hook "refs/heads/x $h refs/heads/x $z extra\n")"
check "unknown local commit blocked" 1 "$(hook "refs/heads/x $(printf '%040d' 1) refs/heads/x $z\n")"
check "input without trailing newline still scanned" 1 "$(hook "refs/heads/x $leak_sha refs/heads/x $z")"

# 11. configuration weakening in a change is not trusted: scanning with the base configuration still detects
r=$(new_repo weaken); cp "$r/.betterleaks.toml" "$T/base.toml"
cat > "$r/.betterleaks.toml" <<'EOF'
title = "weakened"
[extend]
useDefault = false
EOF
echo "token=$(new_secret)" > "$r/leak.txt"; git -C "$r" add -A && git -C "$r" commit -q -m weaken
check "weakened config in change misses the leak" 0 "$(scan "$r" history)"
check "base (trusted) config still detects" 3 "$(scan "$r" history --config "$T/base.toml")"

# 12. exit code survives when invoked from zsh and inside a pipeline caller
r=$(new_repo shells); echo "token=$(new_secret)" > "$r/leak.txt"; git -C "$r" add leak.txt
if command -v zsh >/dev/null 2>&1; then
  check "exit code from zsh caller" 3 "$(cd "$r" && zsh -fc './scripts/secret-scan.sh staged >/dev/null 2>&1; echo $?')"
else
  echo "skip exit code from zsh caller (zsh not installed)"
fi
check "exit code from sh caller" 3 "$(cd "$r" && sh -c './scripts/secret-scan.sh staged >/dev/null 2>&1; echo $?')"

# 12b. allow comments in the scanned content do not suppress detection (D-O34)
for tag in gitleaks:allow betterleaks:allow; do
  r=$(new_repo "allow-${tag%%:*}"); echo "token=$(new_secret) # $tag" > "$r/leak.txt"; git -C "$r" add leak.txt
  check "$tag comment: staged scan" 3 "$(scan "$r" staged)"
  git -C "$r" commit -q --no-verify -m leak
  check "$tag comment: history scan" 3 "$(scan "$r" history)"
done

# 12c. ignore files in the scanned repository are refused: the scanner would apply them (D-O34)
entry="leak.txt:fvs-test-token:1" # fingerprint of the placeholder below; it suppresses the finding if applied
ignore_repo() { # sets r (repository with a staged placeholder secret) and s (its copy of the scan script)
  r=$(new_repo "$1"); s="$r/scripts/secret-scan.sh"
  mkdir "$r/sub"; echo "token=$(new_secret)" > "$r/leak.txt"; git -C "$r" add leak.txt
}
refusal() { # log; prints which ignore-file control refused the scan, so that exit code 2 is not taken on trust
  if grep -q "ignore file in the working tree is not allowed" "$1"; then echo worktree
  elif grep -q "tracked ignore file is not allowed" "$1"; then echo tracked
  elif grep -q "cannot list tracked files" "$1"; then echo lookup
  else echo none; fi
}
scan_why() { # dir script mode [args...]; prints the exit code and the refusing control from this run's own output
  local dir="$1" script="$2" log="$outputs/why-$RANDOM-$RANDOM.log" rc; shift 2
  (cd "$dir" && "$script" "$@") > "$log" 2>&1; rc=$?
  echo "$rc $(refusal "$log")"
}
# Control for the checks below that expect "3 none" with an ignore file the scanner should not read: the entry
# does suppress the finding where the scanner applies it. The scanner is run directly, with the arguments of a
# staged scan, because the script refuses to run it once an ignore file is present.
ignore_repo ignore-entry
applied() { # label; prints the scanner's own exit code
  (cd "$r" && "$BETTERLEAKS_BIN" git "$r" --config "$r/.betterleaks.toml" --redact --exit-code 3 --no-banner \
    --no-color --ignore-gitleaks-allow --pre-commit --staged) > "$outputs/ignore-entry-$1.log" 2>&1
  echo $?
}
check "scanner run directly, no ignore file: staged secret detected (control)" 3 "$(applied none)"
echo "$entry" > "$r/.gitleaksignore"
check "scanner run directly, ignore entry in root: finding suppressed" 0 "$(applied entry)"
for name in .gitleaksignore .betterleaksignore; do
  ignore_repo "ignore-root${name%ignore}"; echo "$entry" > "$r/$name"
  check "untracked $name in root: staged scan" "2 worktree" "$(scan_why "$r" "$s" staged)"
  git -C "$r" commit -q --no-verify -m leak
  check "untracked $name in root: history scan" "2 worktree" "$(scan_why "$r" "$s" history)"
done
# The scanner applies the root file from any directory, so the root is checked wherever the scan runs from.
ignore_repo ignore-root-sub; echo "$entry" > "$r/.gitleaksignore"
check "untracked ignore file in root, run from a subdirectory: staged scan" "2 worktree" "$(scan_why "$r/sub" "$s" staged)"
git -C "$r" commit -q --no-verify -m leak
check "untracked ignore file in root, run from a subdirectory: history scan" "2 worktree" "$(scan_why "$r/sub" "$s" history)"
# The scanner reads a subdirectory's file only when it runs from there. If it read it from the root as well,
# the first check of each pair would return 0 and the refused locations would have to be widened.
ignore_repo ignore-cwd; echo "$entry" > "$r/sub/.gitleaksignore"
check "untracked ignore file in a subdirectory, run from the root: staged scan detects" "3 none" "$(scan_why "$r" "$s" staged)"
check "untracked ignore file in the directory the scan runs from: staged scan" "2 worktree" "$(scan_why "$r/sub" "$s" staged)"
git -C "$r" commit -q --no-verify -m leak
check "untracked ignore file in a subdirectory, run from the root: history scan detects" "3 none" "$(scan_why "$r" "$s" history)"
check "untracked ignore file in the directory the scan runs from: history scan" "2 worktree" "$(scan_why "$r/sub" "$s" history)"
# A name that differs only in letter case is the scanner's file where the file system ignores case (refused),
# and another file where it keeps case (the scanner does not read it, so the secret is detected).
ignore_repo ignore-case; echo "$entry" > "$r/.GitLeaksIgnore"
if [ -e "$r/.gitleaksignore" ]; then fs="ignores case"; expected="2 worktree"; else fs="keeps case"; expected="3 none"; fi
check "untracked .GitLeaksIgnore in root (file system $fs): staged scan" "$expected" "$(scan_why "$r" "$s" staged)"
git -C "$r" commit -q --no-verify -m leak
check "untracked .GitLeaksIgnore in root (file system $fs): history scan" "$expected" "$(scan_why "$r" "$s" history)"
ignore_repo ignore-gitignored; echo ".gitleaksignore" > "$r/.gitignore"; git -C "$r" add .gitignore; echo "$entry" > "$r/.gitleaksignore"
check "untracked ignore file listed in .gitignore: staged scan" "2 worktree" "$(scan_why "$r" "$s" staged)"
# Tracked ignore files are refused even where the scanner does not read them now. The paths under sub/up spell
# each name in capitals, so that every letter of the name is matched in both cases.
for path in .gitleaksignore sub/.betterleaksignore sub/.GitLeaksIgnore .betterleaksignore \
            sub/up/.GITLEAKSIGNORE sub/up/.BETTERLEAKSIGNORE; do
  ignore_repo "ignore-tracked-${path//[.\/]/_}"; mkdir -p "$(dirname "$r/$path")"; echo "$entry" > "$r/$path"
  git -C "$r" add "$path" && rm "$r/$path"
  check "$path in the index only: staged scan" "2 tracked" "$(scan_why "$r" "$s" staged)"
  check "$path in the index only, run from a subdirectory: staged scan" "2 tracked" "$(scan_why "$r/sub" "$s" staged)"
  check "$path in the index only, literal pathspecs set in the environment: staged scan" "2 tracked" \
    "$(GIT_LITERAL_PATHSPECS=1 scan_why "$r" "$s" staged)"
  git -C "$r" commit -q --no-verify -m leak
  check "$path committed, absent from the working tree: history scan" "2 tracked" "$(scan_why "$r" "$s" history)"
done
# Removing the ignore file restores the normal result; an ignore file is refused whatever the scan would find.
ignore_repo ignore-restore; echo "$entry" > "$r/.gitleaksignore"; git -C "$r" add .gitleaksignore
check "tracked ignore file present: staged scan" "2 worktree" "$(scan_why "$r" "$s" staged)"
git -C "$r" rm -q -f .gitleaksignore
check "ignore file removed: staged secret detected again" "3 none" "$(scan_why "$r" "$s" staged)"
echo "$entry" > "$r/.gitleaksignore"; git -C "$r" add .gitleaksignore && git -C "$r" commit -q --no-verify -m leak
git -C "$r" rm -q .gitleaksignore && git -C "$r" commit -q --no-verify -m "remove ignore file"
check "ignore file only in earlier history: history scan detects" "3 none" "$(scan_why "$r" "$s" history)"
r=$(new_repo ignore-clean); s="$r/scripts/secret-scan.sh"
: > "$r/.betterleaksignore"; echo "more clean text" >> "$r/README.md"; git -C "$r" add README.md
check "empty ignore file with a clean change: staged scan" "2 worktree" "$(scan_why "$r" "$s" staged)"
check "empty ignore file with a clean change: history scan" "2 worktree" "$(scan_why "$r" "$s" history)"
rm "$r/.betterleaksignore"
check "ignore file removed: clean staged change passes" "0 none" "$(scan_why "$r" "$s" staged)"
check "ignore file removed: clean history passes" "0 none" "$(scan_why "$r" "$s" history)"
ignore_repo ignore-similar; echo "$entry" > "$r/sub/x.gitleaksignore"; git -C "$r" add sub/x.gitleaksignore
check "file whose name only ends like an ignore file is not refused" "3 none" "$(scan_why "$r" "$s" staged)"
# The tracked-file lookup failing is an error, not a pass (the history scan itself does not read the index).
r=$(new_repo ignore-index); s="$r/scripts/secret-scan.sh"; echo garbage > "$r/.git/index"
check "unreadable index: history scan" "2 lookup" "$(scan_why "$r" "$s" history)"
# The CI layout: the trusted script and configuration are outside the scanned repository, with --config and --rev.
mkdir "$T/trusted" && cp "$repo_src/scripts/secret-scan.sh" "$repo_src/.betterleaks.toml" "$T/trusted/" || exit 2
ci_scan() { scan_why "$r" "$T/trusted/secret-scan.sh" history --config "$T/trusted/.betterleaks.toml" --rev "$(git -C "$r" rev-parse HEAD)"; }
ignore_repo ignore-ci; git -C "$r" commit -q --no-verify -m leak
check "trusted script outside the repository: secret detected (control)" "3 none" "$(ci_scan)"
echo "$entry" > "$r/.gitleaksignore"
check "trusted script outside the repository: untracked ignore file in root" "2 worktree" "$(ci_scan)"
git -C "$r" add .gitleaksignore && git -C "$r" commit -q --no-verify -m "add ignore file" && rm "$r/.gitleaksignore"
check "trusted script outside the repository: committed ignore file, absent from the working tree" "2 tracked" "$(ci_scan)"
r=$(new_repo ignore-ci-allow); echo "token=$(new_secret) # gitleaks:allow" > "$r/leak.txt"
git -C "$r" add leak.txt && git -C "$r" commit -q --no-verify -m leak
check "trusted script outside the repository: allow comment" "3 none" "$(ci_scan)"
# Hooks: an untracked ignore file must not let a commit or a push through.
ignore_repo ignore-hook; git -C "$r" config --local core.hooksPath scripts/hooks; echo "$entry" > "$r/.gitleaksignore"
git -C "$r" commit -q -m leak > "$outputs/ignore-hook-commit.log" 2>&1; check "pre-commit hook blocks commit with ignore file" 1 "$?"
check "pre-commit hook blocks commit with ignore file: reason" worktree "$(refusal "$outputs/ignore-hook-commit.log")"
git -C "$r" reset -q && rm "$r/leak.txt"
git init -q --bare "$T/remote-ignore.git" || exit 2
git -C "$r" push -q "$T/remote-ignore.git" HEAD:refs/heads/main > "$outputs/ignore-hook-push.log" 2>&1
check "pre-push hook blocks push with ignore file" 1 "$?"
check "pre-push hook blocks push with ignore file: reason" worktree "$(refusal "$outputs/ignore-hook-push.log")"
rm "$r/.gitleaksignore"
git -C "$r" push -q "$T/remote-ignore.git" HEAD:refs/heads/main > "$outputs/ignore-hook-push2.log" 2>&1
check "ignore file removed: clean push allowed" 0 "$?"

# 13. masking: no placeholder secret appears in any captured output
leaked=0
while IFS= read -r s; do
  [ -n "$s" ] || continue
  if grep -rqF -- "$s" "$outputs"; then leaked=$((leaked + 1)); fi
done < "$SECRETS"
check "no raw secret in outputs ($(wc -l < "$SECRETS" | tr -d ' ') secrets)" 0 "$leaked"

echo "passed $pass, failed $failed"
[ "$failed" -eq 0 ]
