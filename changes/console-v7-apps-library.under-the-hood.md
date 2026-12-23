Console extension API: a menu item (`MenuItem`, as a row action returns it) takes an optional `reason`, the text the
menu shows under the label when the action can't run for that row. The item stays reachable by the arrow keys so the
reason can be read, and choosing it does nothing. With `disabled` also set, `reason` wins. Adding it changes nothing
for existing extensions.
