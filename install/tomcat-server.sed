# Tomcat's conf/server.xml, in the Docker image (docker/server.Dockerfile) and in a native install
# (install/install-native.sh), run as `sed -E -z -f` (the whole file at once): Tomcat's error pages leave out its
# version. The valve goes in each Host, before its end tag, unless the file already names an ErrorReportValve (one an
# operator configured stays as it is).
/ErrorReportValve/!s#([[:blank:]]*)(</Host>)#\1  <Valve className="org.apache.catalina.valves.ErrorReportValve" showServerInfo="false"/>\n\1\2#g
