Dependencies: PostgreSQL 18.7 (Docker), cloudflared 2026.12.0, classgraph 4.8.201 and Tomcat 9.0.125 (server; native
installs download it during the update), and patch updates to the console's libraries (#426). A URL too long for
Tomcat gets 414 (URI Too Long) instead of 400 (Bad Request).
