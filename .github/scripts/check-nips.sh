#!/usr/bin/env bash
# Lists the supported NIPs (see .github/nips.env) that changed since the pinned revision of the NIPs repository.
# Exits with status 1 if any of them changed, 0 otherwise. Set GITHUB_TOKEN to avoid rate limits.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../nips.env
source "${script_dir}/../nips.env"

api="https://api.github.com/repos/nostr-protocol/nips/compare/${NIPS_COMMIT}...master"
auth=()
if [[ -n "${GITHUB_TOKEN:-}" ]]; then
  auth=(-H "Authorization: Bearer ${GITHUB_TOKEN}")
fi

# "${auth[@]+...}": expanding an empty array fails with "set -u" in bash < 4.4 (e.g. macOS)
response="$(curl -fsSL ${auth[@]+"${auth[@]}"} -H "Accept: application/vnd.github+json" "${api}")"

changed_files="$(printf '%s' "${response}" | python3 -c '
import json, sys
data = json.load(sys.stdin)
for f in data.get("files", []):
    print(f["filename"])
    if f.get("previous_filename"):
        print(f["previous_filename"])
')"

changed=()
for nip in ${NIPS_SUPPORTED}; do
  if grep -qxF "${nip}.md" <<< "${changed_files}"; then
    changed+=("${nip}")
  fi
done

if [[ ${#changed[@]} -eq 0 ]]; then
  echo "No supported NIP changed since ${NIPS_COMMIT} (${NIPS_COMMIT_DATE})."
  exit 0
fi

for nip in "${changed[@]}"; do
  url="https://github.com/nostr-protocol/nips/compare/${NIPS_COMMIT}...master"
  message="NIP-${nip} changed since the pinned revision ${NIPS_COMMIT:0:10} (${NIPS_COMMIT_DATE}): review ${url} and update .github/nips.env"
  if [[ -n "${GITHUB_ACTIONS:-}" ]]; then
    echo "::warning file=.github/nips.env,title=NIP-${nip} changed::${message}"
  else
    echo "WARNING: ${message}"
  fi
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    echo "- ${message}" >> "${GITHUB_STEP_SUMMARY}"
  fi
done
exit 1
