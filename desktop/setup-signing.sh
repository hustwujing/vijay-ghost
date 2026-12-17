#!/bin/bash
# Create a per-user development identity once. Never replace a missing pinned key.
set -euo pipefail
umask 077
state="$HOME/Library/Application Support/Vijay Ghost Desktop"
pin="$state/signing.sha1"
name="Vijay Ghost Desktop Local Signing"
mkdir -p "$state"
if [[ -e "$pin" ]]; then
    echo "Signing identity already pinned at $pin"
    exit 0
fi
identities=$(security find-identity -p codesigning)
existing=$(printf '%s\n' "$identities" | awk -F'"' -v label="$name" '$2 == label {print $1}' | awk '{print $2}' | sort -u)
if [[ -n "$existing" ]]; then
    echo "An unpinned identity exists. Check its fingerprint before restoring $pin." >&2
    exit 1
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat >"$tmp/openssl.cnf" <<CONFIG
[req]
prompt = no
distinguished_name = subject
x509_extensions = sign
[subject]
CN = $name
[sign]
basicConstraints = critical,CA:false
keyUsage = critical,digitalSignature
extendedKeyUsage = critical,codeSigning
subjectKeyIdentifier = hash
CONFIG
/usr/bin/openssl req -new -x509 -sha256 -days 3650 -newkey rsa:3072 -nodes \
    -config "$tmp/openssl.cnf" -keyout "$tmp/key.pem" -out "$tmp/cert.pem"
fingerprint=$(/usr/bin/openssl x509 -in "$tmp/cert.pem" -outform der | shasum -a 1 | awk '{print toupper($1)}')
# Files are confined to this private temporary directory. Import a non-exportable key.
security import "$tmp/cert.pem" -t cert
security import "$tmp/key.pem" -t priv -x -T /usr/bin/codesign
identities=$(security find-identity -p codesigning)
grep -Fq "$fingerprint" <<< "$identities" || { echo "Signing identity not found after import" >&2; exit 1; }
printf '%s\n' "$fingerprint" >"$pin"
echo "Created $name"
