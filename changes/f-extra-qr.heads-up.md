Configurations from the upstream project with **Extra QR parameters**: the enrollment QR now uses them, so check that
field before making codes (the editor flags entries it leaves out or can't check). Once saved, the field is one JSON
object, which an earlier release's legacy launcher QR can't read
([UPGRADING.md](https://github.com/MDMesh-app/MDMesh/blob/main/docs/UPGRADING.md#unreleased)).
