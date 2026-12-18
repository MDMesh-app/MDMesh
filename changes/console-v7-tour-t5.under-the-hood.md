Console: What's new reads the release notes with a standard Markdown reader (mdast-util-from-markdown) when the console
is built, so the console no longer carries its own reader. Settings → Updates downloads the reader only when an update
with notes is on offer, and shows the notes as plain text if it can't load.
