#!/bin/bash
# Sedate TV: nightly trial merge of upstream Tiviate (Amitk2108/tiviate, branch main) into sedate/main.
#
# What it does, in order:
#   1. git fetch upstream main (read-only; the only network use besides Gradle, which is offline unless --online).
#   2. Stops early, with a result file, if sedate/main already contains upstream/main.
#   3. Makes a NEW branch sedate/nightly-merge-<date> off sedate/main, in a NEW worktree
#      ~/Developer/tiviate-worktrees/nightly-merge-<date>, and merges upstream/main into it there.
#   4. Builds the plain and the Sedate debug APKs, then runs the unit tests (plain build, and -Psedate).
#   5. Writes a short result to ~/Developer/tiviate-artifacts/nightly-merge/<date>/result.md and copies it to
#      ~/Developer/tiviate-artifacts/nightly-merge/LATEST.md; logs sit beside it.
#
# It never pushes, never changes sedate/main, the main clone's checked-out branch or any other worktree.
# On a conflict or a failure it stops and leaves the branch and the worktree for inspection.
# When everything passes it keeps the branch (to review and merge by hand) and removes only its own clean worktree.
#
# Exit codes: 0 merged and green, or nothing new; 1 build or tests failed; 2 merge conflict; 3 setup problem.
# Options: --online   let Gradle download new dependencies (default: --offline, using this Mac's cache)
#          --keep     keep the worktree even when everything passes
set -u

REPO="${SEDATE_REPO:-$HOME/Developer/tiviate}"
WORKTREES="${SEDATE_WORKTREES:-$HOME/Developer/tiviate-worktrees}"
ARTIFACTS="${SEDATE_ARTIFACTS:-$HOME/Developer/tiviate-artifacts/nightly-merge}"
BASE="${SEDATE_BASE:-sedate/main}"
UPSTREAM_REMOTE="upstream"
# For a rehearsal only: another ref to merge instead of upstream/main, and another name for the branch and worktree.
UPREF="${SEDATE_UPSTREAM_REF:-$UPSTREAM_REMOTE/main}"
NAME="${SEDATE_NAME:-nightly-merge}"
UPSTREAM_URL="https://github.com/Amitk2108/tiviate.git"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:$PATH"
export GIT_TERMINAL_PROMPT=0
# Known failures on this Mac that say nothing about the merge (see SEDATE-BRIEF.md / SEDATE-PARALLEL.md):
# PhoneLinkTest needs port 8765, which Anki holds; PhoneAddressTest.theSameAnswerAgainIsNotPassedOn is flaky.
KNOWN_FAILURES="${SEDATE_KNOWN_FAILURES:-PhoneLinkTest.* PhoneAddressTest.theSameAnswerAgainIsNotPassedOn}"

OFFLINE="--offline"
KEEP=0
for arg in "$@"; do
    case "$arg" in
        --online) OFFLINE="" ;;
        --keep) KEEP=1 ;;
        *) echo "unknown option: $arg" >&2; exit 3 ;;
    esac
done

STAMP="$(date +%Y-%m-%d)"
OUT="$ARTIFACTS/$STAMP"
[ -e "$OUT" ] && STAMP="$(date +%Y-%m-%d-%H%M)" && OUT="$ARTIFACTS/$STAMP"
BRANCH="sedate/$NAME-$STAMP"
WT="$WORKTREES/$NAME-$STAMP"
mkdir -p "$OUT" || exit 3
RESULT="$OUT/result.md"
STARTED="$(date '+%Y-%m-%d %H:%M %Z')"

# One run at a time.
LOCK="$ARTIFACTS/.lock"
if ! mkdir "$LOCK" 2>/dev/null; then
    echo "Another nightly merge is running ($LOCK exists)." >&2
    exit 3
fi
trap 'rmdir "$LOCK" 2>/dev/null' EXIT

finish() { # status, exit code, details...
    local status="$1" code="$2"; shift 2
    {
        echo "# Nightly upstream merge: $status"
        echo
        echo "- Started: $STARTED; finished: $(date '+%Y-%m-%d %H:%M %Z')"
        echo "- Base: $BASE at ${BASE_SHA:-?}; $UPREF at ${UP_SHA:-?} (${UP_COUNT:-?} new upstream commits)"
        [ -n "${MADE_BRANCH:-}" ] && echo "- Branch: $BRANCH (local only, never pushed)"
        [ -n "${MADE_WT:-}" ] && { [ -d "$WT" ] && echo "- Worktree: $WT" || echo "- Worktree: removed (clean)"; }
        echo "- Logs: $OUT"
        echo
        for line in "$@"; do echo "$line"; done
    } > "$RESULT"
    cp "$RESULT" "$ARTIFACTS/LATEST.md"
    [ -n "${MADE_BRANCH:-}" ] && echo "$BASE_SHA $UP_SHA $STAMP $status" > "$ARTIFACTS/last-attempt.txt"
    cat "$RESULT"
    exit "$code"
}

g() { git -C "$REPO" "$@"; }

[ -d "$REPO/.git" ] || [ -f "$REPO/.git" ] || finish "SETUP PROBLEM" 3 "No repository at $REPO."
g rev-parse --verify -q "$BASE" >/dev/null || finish "SETUP PROBLEM" 3 "Branch $BASE does not exist in $REPO."
if [ "$(g remote get-url "$UPSTREAM_REMOTE" 2>/dev/null)" != "$UPSTREAM_URL" ]; then
    finish "SETUP PROBLEM" 3 "Remote '$UPSTREAM_REMOTE' in $REPO is not $UPSTREAM_URL; not fetching anything."
fi

# 1. Fetch (read-only).
if ! g fetch --no-tags "$UPSTREAM_REMOTE" main > "$OUT/fetch.log" 2>&1; then
    finish "FETCH FAILED" 3 "git fetch from GitHub failed; see fetch.log. Nothing was changed."
fi
BASE_SHA="$(g rev-parse --short "$BASE")"
UP_SHA="$(g rev-parse --short "$UPREF")"
UP_COUNT="$(g rev-list --count "$BASE..$UPREF")"

# 2. Nothing new?
if [ "$UP_COUNT" = "0" ]; then
    finish "NOTHING NEW" 0 "$BASE already contains upstream/main. No branch or worktree was made."
fi
g log --oneline "$BASE..$UPREF" > "$OUT/upstream-commits.txt"
# Same pair as the last attempt: its branch already shows the answer, so no new branch every night.
if [ -f "$ARTIFACTS/last-attempt.txt" ]; then
    read -r L_BASE L_UP L_STAMP L_STATUS < "$ARTIFACTS/last-attempt.txt"
    if [ "$L_BASE" = "$BASE_SHA" ] && [ "$L_UP" = "$UP_SHA" ]; then
        finish "NO CHANGE SINCE $L_STAMP" 0 "Neither $BASE nor upstream/main moved since the attempt of $L_STAMP ($L_STATUS)." \
            "See $ARTIFACTS/$L_STAMP/result.md and branch sedate/$NAME-$L_STAMP."
    fi
fi

# 3. Fresh branch and worktree, then the merge.
if g rev-parse --verify -q "$BRANCH" >/dev/null || [ -e "$WT" ]; then
    finish "SETUP PROBLEM" 3 "$BRANCH or $WT already exists; left alone."
fi
if ! g worktree add -b "$BRANCH" "$WT" "$BASE" > "$OUT/worktree.log" 2>&1; then
    finish "SETUP PROBLEM" 3 "Could not make the worktree; see worktree.log."
fi
MADE_BRANCH=1
MADE_WT=1
[ -f "$REPO/local.properties" ] && cp "$REPO/local.properties" "$WT/"

w() { git -C "$WT" -c user.name=rburns51 -c user.email=50805635+rburns51@users.noreply.github.com "$@"; }
if ! w merge --no-ff --no-edit -m "Merge $UPREF ($UP_SHA) into $BASE (nightly trial)" "$UPREF" > "$OUT/merge.log" 2>&1; then
    CONFLICTS="$(w diff --name-only --diff-filter=U)"
    if [ -n "$CONFLICTS" ]; then
        finish "CONFLICT" 2 "The merge stopped on conflicts in these files (left unresolved in the worktree):" "" \
            "$(echo "$CONFLICTS" | sed 's/^/- /')" "" \
            "To look: cd $WT && git status. To drop it: git -C $REPO worktree remove --force $WT && git -C $REPO branch -D $BRANCH"
    fi
    finish "MERGE FAILED" 2 "git merge failed without conflicts; see merge.log."
fi
MERGE_SHA="$(w rev-parse --short HEAD)"

# 4. Build both variants, then the unit tests.
cd "$WT" || finish "SETUP PROBLEM" 3 "Cannot enter $WT."
step() { # name, gradle args...
    local name="$1"; shift
    sh ./gradlew "$@" $OFFLINE --console=plain > "$OUT/$name.log" 2>&1
}
FAILED_STEPS=""
step build-plain :app:assembleDebug || FAILED_STEPS="$FAILED_STEPS build-plain"
step build-sedate :app:assembleDebug -Psedate || FAILED_STEPS="$FAILED_STEPS build-sedate"
if [ -n "$FAILED_STEPS" ]; then
    HINT=""
    [ -n "$OFFLINE" ] && grep -qiE "offline|could not resolve|no cached version" "$OUT"/build-*.log && \
        HINT="Gradle ran offline and could not find a dependency upstream added: run again with --online."
    finish "BUILD FAILED" 1 "Merge commit $MERGE_SHA builds with errors in:$FAILED_STEPS (see the logs)." "$HINT" \
        "$(grep -hE '^e: |error:|What went wrong' "$OUT"/build-*.log | head -15 | sed 's/^/    /')"
fi

# Unit tests: failures outside KNOWN_FAILURES fail the run.
check_tests() { # name, results dir -> prints "total failures unexpected-list"
    python3 - "$2" "$KNOWN_FAILURES" <<'PY'
import sys, glob, fnmatch, xml.etree.ElementTree as ET
dirs, known = sys.argv[1], sys.argv[2].split()
total = failed = 0
unexpected = []
for f in glob.glob(dirs + "/**/TEST-*.xml", recursive=True):
    for case in ET.parse(f).getroot().iter("testcase"):
        total += 1
        if case.find("failure") is not None or case.find("error") is not None:
            failed += 1
            name = case.get("classname", "").split(".")[-1] + "." + case.get("name", "")
            if not any(fnmatch.fnmatch(name, k) for k in known):
                unexpected.append(name)
print(total, failed, ",".join(unexpected) or "-")
PY
}
step tests-plain :core:test :app:testDebugUnitTest --continue
read -r P_TOTAL P_FAILED P_UNEXPECTED <<< "$(check_tests plain "$WT")"
mkdir -p "$OUT/results-plain" && cp -R "$WT"/app/build/test-results/testDebugUnitTest "$WT"/core/build/test-results/test "$OUT/results-plain/" 2>/dev/null
step tests-sedate :app:testDebugUnitTest -Psedate --continue
read -r S_TOTAL S_FAILED S_UNEXPECTED <<< "$(check_tests sedate "$WT/app/build/test-results/testDebugUnitTest")"
mkdir -p "$OUT/results-sedate" && cp -R "$WT"/app/build/test-results/testDebugUnitTest "$OUT/results-sedate/" 2>/dev/null

SUMMARY="Unit tests: plain (core + app) $P_TOTAL run, $P_FAILED failed; Sedate (app) $S_TOTAL run, $S_FAILED failed. Known failures ignored: $KNOWN_FAILURES"
if [ "$P_TOTAL" = "0" ] || [ "$S_TOTAL" = "0" ]; then
    finish "TESTS DID NOT RUN" 1 "Merge commit $MERGE_SHA builds, but no test results were found (see tests-*.log)." "$SUMMARY"
fi
if [ "$P_UNEXPECTED" != "-" ] || [ "$S_UNEXPECTED" != "-" ]; then
    finish "TESTS FAILED" 1 "Merge commit $MERGE_SHA builds, but tests failed that are not known failures:" \
        "- plain: $P_UNEXPECTED" "- Sedate: $S_UNEXPECTED" "" "$SUMMARY"
fi

# 5. Green: keep the branch, remove our own worktree if it is clean.
cd "$OUT" || true
if [ "$KEEP" = "0" ] && [ -z "$(git -C "$WT" status --porcelain)" ]; then
    git -C "$REPO" worktree remove --force "$WT" > "$OUT/cleanup.log" 2>&1
fi
finish "MERGED AND GREEN" 0 "Merge commit $MERGE_SHA on $BRANCH builds (plain and Sedate debug) and passes." "$SUMMARY" "" \
    "Nothing was pushed and $BASE is unchanged. To take it: review the branch, then merge it into $BASE yourself."
