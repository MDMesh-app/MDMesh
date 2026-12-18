Console: the sign-in page says when it is open at a plain http:// address of a server whose own address is https.
Signing in can't work there, and it used to end in "Your session expired" with no reason. The page now says to use
https, or localhost through an SSH tunnel, and gives the `ssh -L` command. A native install's summary gives the same
tunnel for the first sign-in.
