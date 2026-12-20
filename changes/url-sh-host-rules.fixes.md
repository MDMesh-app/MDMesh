Installers: `BASE_URL` and the hostname you enter get the host rule the server applies, as the native installer's
`AGENT_ADDRESSES` check already did, so a host it can't use (such as `https://a.1b`, `https://b-.example.com`,
`https://192.168.1.010` or `https://[1:2]`) stops the installer with the reason instead of being installed; so do
`[` and `]` in a path. Two spellings of one IPv6 address (`[fd00:0::1]` and `[fd00::1]`) count once toward the
`AGENT_ADDRESSES` limit, as on the server, and a bad entry's message names `AGENT_ADDRESSES` rather than the base URL.
