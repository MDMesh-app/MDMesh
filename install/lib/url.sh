#!/usr/bin/env bash
# Shared BASE_URL and hostname rules for the installers (setup.sh, install/install-native.sh; quickstart.sh keeps a verbatim copy of
# the functions between the markers below, which CI checks). Source this file; do not execute it. bash 3.2 compatible
# (quickstart may run under macOS's bash).
#
# BASE_URL is the public address devices and the console use. It is written into .env, which three readers parse (bash
# sourcing it in setup.sh, docker compose, and a person), into Tomcat's ROOT.xml as an XML attribute value, and into the
# enrollment QR. So it is an ALLOWLIST, not a list of bad characters: anything a reader could expand, strip or execute
# ($, `, \, ;, quotes, spaces, …) never gets in. A BASE_URL must be:
#   - http:// or https://, in any letter case (RFC 3986: the scheme is case-insensitive); it is rewritten in lowercase;
#   - then a host the server takes (a stricter subset of java.net.URI's): an IPv4 address (no leading zeros), a name
#     (letters, digits, "." and "-"; each
#     label starts and ends with a letter or digit, the last one with a letter if there are dots), or a
#     well-formed [bracketed] IPv6 address; optionally followed by :port (1-65535);
#   - then optionally a /path of letters, digits and . _ : / + = , -   (no "~": after a ":" in an assignment, bash
#     expands ~ and ~user, so `. ./.env` would read https://x/a:~/b as https://x/a:/root/b)
# Refused outright: user info (user@host), a query (?) or fragment (#), and "%" (percent-escapes are not accepted; a
# base URL has no need for them).
# Not checked: "." and ".." path segments (a /path is used as it is). This only validates: escaping the values written
# into ROOT.xml is a separate job, done where they are written.

# >>> url.sh functions (quickstart.sh keeps a verbatim copy) >>>
# The character sets, spelled out: a range such as [A-Za-z0-9] follows the locale's collation, and under en_US.UTF-8
# bash matches thousands of non-ASCII letters with it (https://ｅxample.com would pass).
_MDM_ALNUM=ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789
_MDM_HEX=0123456789ABCDEFabcdef
_MDM_DIGITS=0123456789
# _mdm_uri_host HOST [current]: succeeds when HOST, of the characters _mdm_hostport_problem allows, is one the server
# takes (a stricter subset of java.net.URI's): an IPv4 address, a host name (with dots, its last label starts with a
# letter), or a well-formed [IPv6] address. "current" lets IPv4 numbers have leading zeros (up to 3 digits). Only after the
# character checks: the ranges here follow the locale (see _MDM_ALNUM).
_mdm_uri_host() {
  local h=$1 o='(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])' g='[0-9a-fA-F]{1,4}' l='[a-zA-Z0-9-]*[a-zA-Z0-9]' lo hi
  [ "${2-}" != current ] || o='(25[0-5]|2[0-4][0-9]|[01]?[0-9]?[0-9])'
  case "$h" in
    \[*\]) h=${h#\[}; h=${h%\]} ;;
    *) [[ $h =~ ^($o\.){3}$o$ || $h =~ ^[a-zA-Z0-9]($l)?$ || $h =~ ^([a-zA-Z0-9]($l)?\.)+[a-zA-Z]($l)?$ ]]; return ;;
  esac
  [[ $h =~ ^(.*:)($o\.){3}$o$ ]] && h=${BASH_REMATCH[1]}0:0   # an IPv4 tail stands for two groups
  case "$h" in *::*) lo=${h%%::*} hi=${h#*::} ;; *) [[ $h =~ ^($g:){7}$g$ ]]; return ;; esac
  [[ $lo =~ ^($g(:$g)*)?$ && $hi =~ ^($g(:$g)*)?$ ]] || return 1
  lo=${lo//[!:]}${lo:+:} hi=${hi//[!:]}${hi:+:}                 # one : per group; :: stands for at least one
  [ $((${#lo} + ${#hi})) -le 7 ]
}
# _mdm_hostport_problem HOSTPORT [current]: prints why HOSTPORT is not host[:port] as described above; prints nothing when
# it is. "current" (mdm_check_current_base_url) takes any name of letters, digits, "." and "-" with no empty label and no
# "-" at either end, and leading zeros in an IPv6 address's IPv4 tail, as releases before 0.7.0 did.
_mdm_hostport_problem() {
  local hp=$1 host='' port='' v6=''
  case "$hp" in
    \[*)
      v6=${hp#\[}
      case "$v6" in *\]*) ;; *) echo "\"$hp\" has no closing ]"; return ;; esac
      port=${v6#*\]}; v6=${v6%%\]*}
      case "$v6" in ''|*[!${_MDM_HEX}:.]*) false ;; *) _mdm_uri_host "[$v6]" "${2-}" ;; esac \
        || { echo "\"[$v6]\" is not an IPv6 address"; return; }
      case "$port" in '') return ;; :*) port=${port#:}; [ -n "$port" ] || port=- ;; *) echo "\"$hp\": only :port may follow ]"; return ;; esac ;;
    *)
      host=${hp%%:*}
      case "$hp" in *:*) port=${hp#*:}; [ -n "$port" ] || port=- ;; esac
      case "$host" in
        '') echo 'it has no host (expected e.g. mdm.example.com)'; return ;;
        *[!${_MDM_ALNUM}.-]*|.*|*.|-*|*-|*..*) false ;;
        *) [ "${2-}" = current ] || _mdm_uri_host "$host" ;;
      esac || { echo "\"$host\" is not a host name or IPv4 address (each label starts and ends with a letter or" \
        "digit, the last one with a letter; IPv4 is four numbers 0-255 without leading zeros)"; return; } ;;
  esac
  case "$port" in
    '') ;;                                                                     # no port
    *[!${_MDM_DIGITS}]*) echo "\"$hp\" does not end in a port number after the colon"; return ;;
    0*) echo "\"$hp\" has an invalid port (a port is 1-65535, with no leading zero)"; return ;;
  esac
  # Length first, so the numeric compare never sees a value too big for the shell's integer.
  [ -z "$port" ] || { [ "${#port}" -le 5 ] && [ "$port" -ge 1 ] && [ "$port" -le 65535 ]; } \
    || echo "\"$hp\" has a port outside 1-65535"
}

# mdm_check_base_url VAR [WHAT [current]]: checks the URL held in the variable named VAR. When it passes, VAR's scheme is
# rewritten in lowercase (HTTPS://… becomes https://…; nothing else changes) and it succeeds. Otherwise it prints why to
# stderr, naming the setting as WHAT (default: public base URL), leaves VAR alone and fails. It takes a variable name,
# not the value, so the caller's variable is normalised in place.
mdm_check_base_url() {
  local url=${!1-} rest='' bad='' why=''
  case "$url" in
    '')                             why='it is empty' ;;
    *@*)                            why='it contains "@": a base URL takes no user name or password (user@host)' ;;
    *\?*|*#*)                       why='it contains "?" or "#": a base URL takes no query or fragment' ;;
    *%*)                            why='it contains "%": percent-escapes are not accepted in a base URL' ;;
    *[!${_MDM_ALNUM}._:/+=,\[\]-]*)
      bad=${url//[${_MDM_ALNUM}._:\/+=,\[\]-]/}; bad=${bad:0:1}
      case "$bad" in \') bad="\"'\"" ;; [[:print:]]) bad="'$bad'" ;; *) bad=$(printf '%q' "$bad") ;; esac
      why="it contains $bad, which is not allowed (only letters, digits and . _ : / + = , [ ] -)" ;;
    [Hh][Tt][Tt][Pp]://*)           rest=${url#*://}; url="http://$rest" ;;
    [Hh][Tt][Tt][Pp][Ss]://*)       rest=${url#*://}; url="https://$rest" ;;
    *)                              why='it must start with http:// or https:// (e.g. https://mdm.example.com)' ;;
  esac
  case "$rest" in
    [Hh][Tt][Tt][Pp]://*|[Hh][Tt][Tt][Pp][Ss]://*) why='it has the scheme twice (where a hostname is asked for, enter the name only)' ;;
  esac
  case "$rest" in
    */*[\[\]]*) [ -n "$why" ] || [ "${3-}" = current ] || why='it has "[" or "]" in its path (only an [IPv6] host takes them)' ;;
  esac
  [ -n "$why" ] || why=$(_mdm_hostport_problem "${rest%%/*}" "${3-}")
  if [ -z "$why" ]; then printf -v "$1" '%s' "$url"; return 0; fi
  url=${!1-}
  case "$url" in *[![:print:]]*) url=$(printf '%q' "$url") ;; esac   # shown as typed, unless that would garble the terminal
  printf 'Invalid %s %s: %s.\n' "${2:-public base URL}" "${url:-(empty)}" "$why" >&2
  return 1
}
# mdm_check_current_base_url VAR: mdm_check_base_url for the address an install already has, which its devices may have
# enrolled with. One that only the rules new in 0.7.0 refuse (a name's form, "[" in the path, [::ffff:1.2.3.004]) is kept, with a
# warning: the server runs with it. It doesn't start on a malformed [IPv6] address, so that is refused here too.
mdm_check_current_base_url() {
  local why
  mdm_check_base_url "$1" 'public base URL' current || return 1
  why=$(mdm_check_base_url "$1" 2>&1) \
    || printf 'Warning: keeping the current base URL, which a new install could not use: %s\n' "${why#Invalid public base URL }" >&2
}
# mdm_check_host VAR [current]: checks that the variable named VAR holds a bare host[:port] as described above, with no
# scheme, path, user@, query or fragment: what the hostname prompts ask for (it becomes BASE_URL and Caddy's site address).
# Otherwise it prints why to stderr and fails. The value is never changed. "current": as in _mdm_hostport_problem.
mdm_check_host() {
  local h=${!1-} bad='' why=''
  case "$h" in
    '')                 why='it is empty' ;;
    *://*)              why='enter the name only, without http:// or https://' ;;
    */*|*\?*|*#*|*@*)   why='enter the name only: no /path, ?query, #fragment or user@' ;;
    *[!${_MDM_ALNUM}.:\[\]-]*)
      bad=${h//[${_MDM_ALNUM}.:\[\]-]/}; bad=${bad:0:1}
      case "$bad" in \') bad="\"'\"" ;; [[:print:]]) bad="'$bad'" ;; *) bad=$(printf '%q' "$bad") ;; esac
      why="it contains $bad, which is not allowed (only letters, digits, . and -, or an [IPv6] address, then an optional :port)" ;;
  esac
  [ -n "$why" ] || why=$(_mdm_hostport_problem "$h" "${2-}")
  [ -z "$why" ] && return 0
  case "$h" in *[![:print:]]*) h=$(printf '%q' "$h") ;; esac
  printf 'Invalid hostname %s: %s.\n' "${h:-(empty)}" "$why" >&2
  return 1
}
# <<< url.sh functions <<<
# _mdm_ipv6_canon ADDR: an IPv6 address (no brackets) _mdm_uri_host took, as the server writes it (Guava's
# toAddrString): lowercase, no leading zeros, the first longest run of 2 or more zero groups as "::"; and
# ::ffff:a.b.c.d as a.b.c.d.
_mdm_ipv6_canon() {
  local h=$1 g z=:0:0:0:0:0:0:0:0: p
  if [[ $h =~ ^(.*:)([0-9]+)\.([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then          # an IPv4 tail is two groups (10#: not octal)
    h=${BASH_REMATCH[1]}$(printf '%x:%x' $((10#${BASH_REMATCH[2]} * 256 + 10#${BASH_REMATCH[3]})) \
      $((10#${BASH_REMATCH[4]} * 256 + 10#${BASH_REMATCH[5]})))
  fi
  case "$h" in ::*) h=0$h ;; esac; case "$h" in *::) h=${h}0 ;; esac
  g=${h//[!:]}; h=${h/::/${z:0:$((17 - 2 * ${#g}))}}   # "::" as the zero groups it stands for: 8 groups in all
  # shellcheck disable=SC2086  # split into the 8 groups
  p=:$(printf '%x:' 0x${h//:/ 0x})                     # :g1:…:g8: without leading zeros
  case "$p" in
    :0:0:0:0:0:ffff:*) g=${p#:0:0:0:0:0:ffff:}; g=${g%:}
      printf '%d.%d.%d.%d' $((0x${g%:*} >> 8)) $((0x${g%:*} & 255)) $((0x${g#*:} >> 8)) $((0x${g#*:} & 255)); return ;;
  esac
  while [ ${#z} -ge 5 ]; do case "$p" in *"$z"*) p=${p/"$z"/::}; break ;; esac; z=${z%0:}; done   # longest run first
  case "$p" in ::*) ;; *) p=${p#:} ;; esac; case "$p" in *::) ;; *) p=${p%:} ;; esac
  printf '%s' "$p"
}
# _mdm_origin URL: scheme://host[:port] of a URL mdm_check_base_url passed, as the server compares addresses: the host
# in lowercase, an IPv6 one as _mdm_ipv6_canon writes it, the default port (443, 80) and any path dropped.
_mdm_origin() {
  local scheme=${1%%://*} hp=${1#*://} h
  hp=$(printf '%s' "${hp%%/*}" | tr '[:upper:]' '[:lower:]')
  case "$hp" in
    \[*) h=${hp%%]*}; h=$(_mdm_ipv6_canon "${h#\[}"); case "$h" in *:*) h="[$h]" ;; esac; hp=$h${hp#*]} ;;
  esac
  case "$scheme:$hp" in https:*:443) hp=${hp%:443} ;; http:*:80) hp=${hp%:80} ;; esac
  printf '%s://%s' "$scheme" "$hp"
}
# mdm_check_agent_addresses LIST BASE_URL: checks AGENT_ADDRESSES as far as an installer can before the server stops:
# each comma-separated entry like a base URL (no scheme means https), and at most 2 distinct addresses besides
# BASE_URL. Otherwise it prints why to stderr and fails. The server applies the exact rule when it starts.
mdm_check_agent_addresses() {
  local a o n=0 seen=' ' addrs
  case "$1" in
    *$'\n'*) echo "AGENT_ADDRESSES has a line break: list the addresses on one line, comma-separated." >&2; return 1 ;;
  esac
  [ -z "$2" ] || seen=" $(_mdm_origin "$2") "
  IFS=, read -ra addrs <<< "$1"
  for a in ${addrs[@]+"${addrs[@]}"}; do
    read -r a <<< "$a"; [ -n "$a" ] || continue
    case "$a" in *://*) ;; *) a="https://$a" ;; esac
    mdm_check_base_url a 'AGENT_ADDRESSES entry' || return 1
    o=$(_mdm_origin "$a")
    case "$seen" in *" $o "*) ;; *) seen="$seen$o "; n=$((n + 1)) ;; esac
  done
  [ "$n" -le 2 ] || { echo "AGENT_ADDRESSES lists $n addresses besides BASE_URL; at most 2 are allowed." >&2; return 1; }
}
