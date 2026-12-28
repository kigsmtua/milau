#!/usr/bin/env bash
# Uploads a bundle to the Maven Central Portal and waits until the Portal has validated it.
#
#   central-upload.sh <bundle.zip> <deployment name>
#
# It never publishes: the deployment is USER_MANAGED, so it waits in the Portal until somebody presses
# Publish or Drop at https://central.sonatype.com/publishing/deployments.
#
# CENTRAL_USERNAME and CENTRAL_PASSWORD are a Portal user token, not the account's own password.
# API: https://central.sonatype.org/publish/publish-portal-api/
set -euo pipefail

bundle=$1
name=$2
api=${CENTRAL_API:-https://central.sonatype.com/api/v1/publisher}
poll_seconds=${CENTRAL_POLL_SECONDS:-10}
polls=90

token=$(printf '%s:%s' "$CENTRAL_USERNAME" "$CENTRAL_PASSWORD" | base64 | tr -d '\n')
if [[ -n ${GITHUB_ACTIONS:-} ]]; then
  echo "::add-mask::$token"
fi

# The token goes through standard input, so that it does not show in the process list.
central() {
  curl --silent --show-error --fail-with-body --request POST --config - "$@" \
    <<<"header = \"Authorization: Bearer $token\""
}

id=$(central --form "bundle=@$bundle" "$api/upload?name=$name&publishingType=USER_MANAGED") || {
  echo "The upload failed: $id" >&2
  exit 1
}
echo "Uploaded $bundle as deployment $id"

for ((i = 0; i < polls; i++)); do
  # A failed poll says nothing about the deployment, so try again.
  status=$(central "$api/status?id=$id") || status='{}'
  state=$(jq --raw-output '.deploymentState // "UNKNOWN"' <<<"$status" 2>/dev/null) || state=UNKNOWN
  echo "Deployment $id: $state"
  case $state in
    VALIDATED)
      echo "Publish or drop it at https://central.sonatype.com/publishing/deployments"
      exit 0
      ;;
    FAILED)
      jq '.errors' <<<"$status"
      exit 1
      ;;
  esac
  sleep "$poll_seconds"
done

echo "Gave up waiting for deployment $id. See https://central.sonatype.com/publishing/deployments" >&2
exit 1
