Console: deleting a user account while its session is still active now ends the session with HTTP 403 instead of
failing subsequent requests with a server error.
