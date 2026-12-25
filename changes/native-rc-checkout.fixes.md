Docs: on a native install, the git commands that move the clone run with `sudo`. Without it, after an earlier
`sudo ./setup.sh --update --native`, git could leave files of the old release in the clone and still report success. The
block that installs a release candidate also works in zsh.
