#!/usr/bin/env bash
# nexxo-fp: 5f9ef69c
# Deploys to Cloud Run. Run it yourself: scripts/deploy.sh <gcp-project-id>
#
# One-time setup:
#   gcloud auth login
#   gcloud services enable run.googleapis.com cloudbuild.googleapis.com \
#     artifactregistry.googleapis.com secretmanager.googleapis.com --project <project>
#   Create these secrets in Secret Manager, using Neon's DIRECT connection
#   (host without "-pooler"):
#     wallet-db-url       jdbc:postgresql://<host>/<database>?sslmode=require
#     wallet-db-username  <role>
#     wallet-db-password  <password>
#   Grant the service's runtime account (by default
#   <project-number>-compute@developer.gserviceaccount.com) the role
#   roles/secretmanager.secretAccessor on the three secrets.
#
# WALLET_ORIGIN overrides the public origin, for a custom domain.
set -euo pipefail
project=${1:-${GCP_PROJECT:-}}
[ -n "$project" ] || { echo "usage: scripts/deploy.sh <gcp-project-id>" >&2; exit 2; }
command -v gcloud >/dev/null || { echo "gcloud is not installed" >&2; exit 2; }
cd "$(dirname "$0")/.."

region=asia-southeast1
service=wallet
# Passkeys are bound to the origin, so it must be known before the first deploy.
number=$(gcloud projects describe "$project" --format='value(projectNumber)')
origin=${WALLET_ORIGIN:-https://$service-$number.$region.run.app}
host=${origin#https://}

gcloud run deploy "$service" \
  --project "$project" \
  --region "$region" \
  --source . \
  --allow-unauthenticated \
  --memory 1Gi \
  --cpu-boost \
  --max-instances 1 \
  --set-env-vars "WALLET_ORIGIN=$origin,WALLET_RP_ID=$host,SERVER_FORWARD_HEADERS_STRATEGY=native" \
  --set-secrets "SPRING_DATASOURCE_URL=wallet-db-url:latest,SPRING_DATASOURCE_USERNAME=wallet-db-username:latest,SPRING_DATASOURCE_PASSWORD=wallet-db-password:latest"

echo "Deployed. Use $origin (passkeys do not work on the service's other URL)."
