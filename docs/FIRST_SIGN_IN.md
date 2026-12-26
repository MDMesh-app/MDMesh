# First sign-in

<sub>[← README](../README.md) · [What is MDMesh](WHAT_IS_MDMESH.md) · [Install](INSTALL.md) · [How phones reach it](HOSTING.md) · **First sign-in** · [Enroll a device](ENROLL.md)</sub>

The installer ends by printing the console's address and a temporary password for the account **admin**.

1. Open the console at that address.
2. Sign in as **admin** with the temporary password.

   <picture>
     <source media="(prefers-color-scheme: dark)" srcset="readme/page-sign-in-dark.webp">
     <img src="readme/page-sign-in-light.webp" alt="The Sign in page: Username, Password and the Sign in button">
   </picture>

3. Choose a new password of at least 8 characters, then select **Set password**.

   <picture>
     <source media="(prefers-color-scheme: dark)" srcset="readme/page-set-password-dark.webp">
     <img src="readme/page-set-password-light.webp" alt="The Choose a new password page: the new password twice, and the Set password button">
   </picture>

4. Sign in once more with the new password.

## If you don't have the password

The installer shows the password only once.

If a quick start stopped partway, finish it: unless you had set your own password, the run that completes it shows a new
one ([The install stopped partway](INSTALL_PROBLEMS.md#the-install-stopped-partway)). A from-source or native install
shows the password only on the run that sets up the database, so a later run says it is unchanged.

The console has no password recovery, so keep the one you choose. See [Lost passwords](OPERATIONS.md#lost-passwords).

## Give other people access

Create an account for each person under **Settings → Users & roles**, instead of sharing **admin**. An account has a
role, and can be limited to some device groups and configurations ([Accounts](USER_MANAGEMENT.md)).

**Next:** [Enroll your first device](ENROLL.md)
