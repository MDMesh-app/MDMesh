Installers: a new `BASE_URL` or hostname gets the host rule the server applies, as the native installer's
`AGENT_ADDRESSES` check already did, so a host it can't use (such as `https://a.1b`, `https://b-.example.com` or
`https://192.168.1.010`) stops the installer with the reason instead of being installed; so do `[` and `]` in a path. An
install that already has such an address keeps it, with a warning, also when you pass it to the installer again. A
malformed IPv6 address such as `https://[1:2]`, which the server doesn't start with, is refused either way. Two
spellings of one IPv6 address (`[fd00:0::1]` and `[fd00::1]`) count once toward the `AGENT_ADDRESSES` limit, as on the
server, and a bad entry's message names `AGENT_ADDRESSES` rather than the base URL.
