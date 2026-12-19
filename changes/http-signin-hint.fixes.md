Console: the sign-in page says why signing in fails when the server's own address is https and the page is open at
plain http. That used to end in "Your session expired" with no reason. At a plain http:// address, the page says to
use https and gives the `ssh -L` tunnel command, which works in Chrome and Firefox; Safari needs the https address. At
http://localhost, where Safari doesn't keep the sign-in, the page says so and points to the https address or Chrome or
Firefox. A native install's summary gives the same tunnel for the first sign-in, with the same browser note.
