Swagger (`/rest/swagger.json`, `/rest/swagger.yaml`) is now off by default (`404`) on both Docker and native installs;
setting `SWAGGER_ENABLED=1` (`swagger.enabled=1`) opts in and still requires console or JWT authentication.
