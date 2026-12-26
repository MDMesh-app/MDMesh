# Deploying MDMesh

<sub>[← README](README.md) · **Deploy** · [Install](docs/INSTALL.md) · [Upgrading](docs/UPGRADING.md) · [Operations](docs/OPERATIONS.md)</sub>

The install guide is split into five short pages. Start at the first, or go straight to
[Install MDMesh](docs/INSTALL.md):

1. [What is MDMesh](docs/WHAT_IS_MDMESH.md)
2. [Install MDMesh](docs/INSTALL.md)
3. [Choose how phones reach it](docs/HOSTING.md)
4. [First sign-in](docs/FIRST_SIGN_IN.md)
5. [Enroll your first device](docs/ENROLL.md)

These pages follow `main`, which can be ahead of the latest release. For the release you install, read them at
[its tag](https://github.com/MDMesh-app/MDMesh/tags).

## On other pages

These sections moved. Old links to them land here.

**Install MDMesh**

<a id="which-install-is-for-me"></a>[Which install is for me?](docs/INSTALL.md) ·
<a id="x86_64-and-arm64"></a>[x86_64 and Arm64](docs/INSTALL.md#before-you-start) ·
<a id="the-address-phones-use"></a>[The address phones use](docs/INSTALL.md#before-you-start) ·
<a id="option-a--quick-start-no-clone-published-images"></a>[Option A: quick start](docs/INSTALL.md#quick-start) ·
<a id="run-the-checked-install"></a>[Run the checked install](docs/INSTALL.md#check-the-script-before-it-runs) ·
<a id="what-the-quick-start-needs"></a>[What the quick start needs](docs/INSTALL.md#before-you-start) ·
<a id="what-the-quick-start-asks-and-creates"></a>[What the quick start asks and creates](docs/INSTALL.md#quick-start) ·
<a id="option-b--from-source-clone--build"></a>[Option B: from source](docs/INSTALL.md#from-source) ·
<a id="what-the-wizard-does"></a>[What the wizard does](docs/INSTALL.md#from-source) ·
<a id="option-c--native-no-docker"></a>[Option C: native, without Docker](docs/INSTALL.md#without-docker) ·
<a id="what-the-native-install-needs"></a>[What the native install needs](docs/INSTALL.md#without-docker)

**Choose how phones reach it**

<a id="how-phones-reach-mdmesh"></a>[How phones reach MDMesh](docs/HOSTING.md) ·
<a id="1-cloudflare-tunnel"></a>[1. Cloudflare Tunnel](docs/HOSTING.md#cloudflare-tunnel) ·
<a id="2-your-own-domain"></a>[2. Your own domain](docs/HOSTING.md#your-own-domain)

**First sign-in and enrolling**

<a id="first-login-and-enrolling-devices"></a>[First login](docs/FIRST_SIGN_IN.md) ·
[Enrolling devices](docs/ENROLL.md) ·
<a id="the-agent-apk-and-the-qr-code"></a>[The agent APK](docs/SERVER_SECURITY.md#the-agent-the-server-hands-out) ·
[The QR code](docs/ENROLL.md#enroll-many-devices-with-one-code)

**Install problems**

<a id="the-install-directory"></a>[The install directory](docs/INSTALL_PROBLEMS.md#the-install-directory-is-refused) ·
<a id="if-the-quick-start-stops-partway"></a>[If the quick start stops partway](docs/INSTALL_PROBLEMS.md#the-install-stopped-partway) ·
<a id="if-the-latest-release-cant-be-looked-up"></a>[If the latest release can't be looked up](docs/INSTALL_PROBLEMS.md#the-latest-release-cant-be-looked-up)

**Settings**

<a id="answering-the-questions-in-advance"></a>[Answering the questions in advance](docs/SETTINGS.md#answering-the-questions-in-advance) ·
<a id="how-the-answers-are-read"></a>[How the answers are read](docs/SETTINGS.md#how-the-answers-are-read) ·
<a id="a-quick-start-with-no-questions"></a>[A quick start with no questions](docs/SETTINGS.md#a-quick-start-with-no-questions) ·
<a id="a-native-install-with-no-questions"></a>[A native install with no questions](docs/SETTINGS.md#a-native-install-with-no-questions) ·
<a id="the-installers-questions-and-options"></a>[The installer's questions and options](docs/SETTINGS.md#native-installer-options)

**Updating, running and securing the server**

<a id="what---update-does"></a>[What --update does](docs/UPGRADING.md#what---update-does) ·
<a id="a-clone-from-04x"></a>[A clone from 0.4.x](docs/UPGRADING.md#from-04x-or-a-clone-ahead-of-the-release) ·
<a id="upgrade"></a>[Upgrade a native install](docs/UPGRADING.md#native-installs) ·
<a id="updates-recovery-and-logs"></a>[Updates](docs/UPGRADING.md) ·
[Recovery](docs/RECOVERY.md) ·
[Logs](docs/OPERATIONS.md#server-logs) ·
<a id="run-the-stack"></a>[Run the stack](docs/OPERATIONS.md#start-and-stop-the-stack) ·
<a id="what-gets-installed"></a>[What gets installed](docs/OPERATIONS.md#the-services-of-a-native-install) ·
<a id="how-the-quick-start-checks-the-release"></a>[How the quick start checks the release](docs/SERVER_SECURITY.md#how-an-install-is-checked)

**Your own proxy and edge rules**

<a id="3-behind-your-own-proxy"></a>[3. Behind your own proxy](docs/PROXY.md#put-mdmesh-behind-your-own-proxy) ·
<a id="your-own-edge-rules"></a>[Your own edge rules](docs/PROXY.md#your-own-edge-rules) ·
<a id="put-a-tls-proxy-in-front"></a>[Put a TLS proxy in front](docs/PROXY.md#put-a-tls-proxy-in-front-of-a-native-install) ·
<a id="where-mdmesh-listens"></a>[Where MDMesh listens](docs/PROXY.md#where-mdmesh-listens) ·
<a id="your-proxys-address-as-mdmesh-sees-it"></a>[Your proxy's address, as MDMesh sees it](docs/PROXY.md#your-proxys-address-as-mdmesh-sees-it) ·
<a id="what-setup-writes"></a>[What setup writes](docs/PROXY.md#what-setup-writes) ·
<a id="your-proxys-configuration"></a>[Your proxy's configuration](docs/PROXY.md#your-proxys-configuration) ·
<a id="https-between-your-proxy-and-mdmesh"></a>[HTTPS between your proxy and MDMesh](docs/PROXY.md#https-between-your-proxy-and-mdmesh) ·
<a id="things-to-watch-for"></a>[Things to watch for](docs/PROXY.md#things-to-watch-for) ·
<a id="the-order-rules-run-in"></a>[The order rules run in](docs/PROXY.md#the-order-rules-run-in) ·
<a id="which-files-are-loaded"></a>[Which files are loaded](docs/PROXY.md#which-files-are-loaded) ·
<a id="check-and-load-a-new-rule"></a>[Check and load a new rule](docs/PROXY.md#check-and-load-a-new-rule) ·
<a id="when-a-rule-breaks-the-edge"></a>[When a rule breaks the edge](docs/PROXY.md#when-a-rule-breaks-the-edge)
