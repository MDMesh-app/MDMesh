Tomcat's error pages no longer show its version, on Docker and native installs. A native install's `server.xml` gets
the setting on its next update. If the file already names an `ErrorReportValve`, even in a comment, it is left as it is,
and the installer says when its error pages still show the version.
