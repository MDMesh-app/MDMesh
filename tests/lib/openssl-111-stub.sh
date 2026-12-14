#!/bin/sh
# An OpenSSL 1.1.1 stand-in for the installer suites (an OpenSSL 1.1.1 host: Ubuntu 20.04, RHEL 8, Amazon Linux 2).
# Copy it into a directory first on PATH as `openssl`. `version` says 1.1.1, and `pkeyutl -help` lists no -rawin
# (added in 3.0), which is how quickstart.sh's mdm_openssl_can_verify tells it can't check a minisign signature.
# Anything else runs the real openssl at STUB_OPENSSL.
: "${STUB_OPENSSL:?openssl-111-stub.sh needs STUB_OPENSSL, the real openssl}"
case "$*" in
  version) echo 'OpenSSL 1.1.1w  11 Sep 2023'; exit 0 ;;
  "pkeyutl -help")
    printf '%s\n' 'Usage: pkeyutl [options]' ' -in infile    Input file - default stdin' ' -sigfile val  Signature file (verify operation only)' \
      ' -verify       Verify with public key' ' -pubin        Input is a public key' ' -keyform PEM|DER|ENGINE  Private key format' >&2
    exit 1 ;;
esac
exec "$STUB_OPENSSL" "$@"
