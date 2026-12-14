#!/usr/bin/env bash
# Volatile BES annotations keep branch and revision out of cache keys.
set -euo pipefail
if git rev-parse --verify HEAD >/dev/null 2>&1; then
  echo "COMMIT_SHA $(git rev-parse HEAD)"
  echo "GIT_BRANCH ${GITHUB_HEAD_REF:-${GITHUB_REF_NAME:-$(git branch --show-current)}}"
  if git diff-index --quiet HEAD --; then
    echo "GIT_TREE_STATUS Clean"
  else
    echo "GIT_TREE_STATUS Modified"
  fi
fi
