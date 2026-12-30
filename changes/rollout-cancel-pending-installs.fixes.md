Agent rollout: cancelling a rollout now immediately retires its undelivered install commands so waiting devices stop
being offered the cancelled build and a replacement rollout can start right away; installs already delivered, earlier
untagged commands, and unrelated manual or configuration app installs are left untouched.
