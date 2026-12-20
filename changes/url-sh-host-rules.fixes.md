Installers: `BASE_URL`, the hostname you enter and each `AGENT_ADDRESSES` entry get the same host rule the server
applies, so a host it can't use (such as `https://a.1b`, `https://b-.example.com` or `https://[1:2]`) stops the
installer with the reason instead of being installed. Two spellings of one IPv6 address (`[fd00:0::1]` and
`[fd00::1]`) count once toward the `AGENT_ADDRESSES` limit, as on the server, and a bad entry's message names
`AGENT_ADDRESSES` rather than the base URL.
