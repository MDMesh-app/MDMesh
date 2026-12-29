Audit log filter: downstream server errors on non-GET requests now propagate instead of being swallowed, and failed
requests record an error outcome even if an exception occurs after a 200 status was set.
