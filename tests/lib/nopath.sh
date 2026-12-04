# shellcheck shell=bash
# Sourced by the installer suites. nopath DIR CMD...: DIR holds a link to every command on PATH except CMD..., so a
# PATH of DIR (and stubs) is this host's without them: a host without minisign, say.
nopath() {
  local d=$1 f n skip; shift; skip=" $* "; mkdir -p "$d"
  local IFS=:; for f in $PATH; do
    case $f in /*) ;; *) continue ;; esac # a relative entry would make a broken link
    for n in "$f"/*; do
      { [ -f "$n" ] && [ -x "$n" ]; } || continue
      case "$skip" in *" ${n##*/} "*) continue ;; esac
      [ -e "$d/${n##*/}" ] || ln -s "$n" "$d/${n##*/}"
    done
  done
}
