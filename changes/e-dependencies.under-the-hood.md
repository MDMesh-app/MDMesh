Dependencies: PostgreSQL 18.7 (Docker), cloudflared 2026.12.0, classgraph 4.8.201, Jackson 2.23.1, MyBatis 3.5.20
and Tomcat 9.0.125 (server; native installs download it during the update). Jackson 2.23.1 fixes CVE-2026-142546,
CVE-2026-142547, CVE-2026-142548 and CVE-2026-150521, and MyBatis 3.5.20 fixes CVE-2026-113730 (in OGNL). A URL too
long for Tomcat gets 414 (URI Too Long) instead of 400 (Bad Request).
