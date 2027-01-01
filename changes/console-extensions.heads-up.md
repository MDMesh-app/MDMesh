Console extension API: check your extensions before you update
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)). The icons are Lucide's:
pass `strokeWidth` instead of styling `stroke-width`, and `IconClose` is 16 pixels by default, not 12. `--accent` is
now the green focus color, and `--hover`, `--pressed` and `--row-selected` are translucent. An `apiClient` call gives
up after 30 seconds (`postForm`: 30 minutes), and a cancelled one rejects with an `AbortError`.
