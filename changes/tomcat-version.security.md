Tomcat's error pages no longer show its version, on Docker and native installs. A native install's `server.xml` gets
the setting on its next update, unless it already configures an `ErrorReportValve`. The native installer's summary
now says that Tomcat's port listens on every network interface, and how to let only your proxy reach it.
