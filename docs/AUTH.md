# Sign-in setup (Microsoft account)

Lickity signs in with the official Microsoft device-code flow. The launcher never sees your
password. It receives tokens from Microsoft, Xbox Live, and Minecraft services.

## What you need

1. An **Azure app registration** with a client (application) ID.
2. Its **Authentication** settings must allow **public client flows** (device code).
3. The app must be **approved for Minecraft services access**. Mojang has historically
   required this for new client IDs before `api.minecraftservices.com` accepts the tokens.
   Check the current requirement before you rely on sign-in in a public release. Without
   approval, sign-in will fail at the Minecraft login step.

## Where the client ID goes

The ID is **never** committed to this repository. The launcher reads it from one of:

- the environment variable `LICKITY_AZURE_CLIENT_ID`, or
- `launcher/local.properties`, key `azure.clientId`. This file is gitignored.

```properties
# launcher/local.properties  (do not commit)
azure.clientId=00000000-0000-0000-0000-000000000000
```

## The sign-in chain

| Step | Endpoint | Purpose |
|------|----------|---------|
| Device code | `login.microsoftonline.com/consumers/oauth2/v2.0/devicecode` | Shows a short code and a URL |
| Token | `login.microsoftonline.com/consumers/oauth2/v2.0/token` | Polls until you approve |
| Xbox Live | `user.auth.xboxlive.com/user/authenticate` | Xbox user token |
| XSTS | `xsts.auth.xboxlive.com/xsts/authorize` | Minecraft-scoped token |
| Minecraft login | `api.minecraftservices.com/authentication/login_with_xbox` | Minecraft access token |
| Ownership | `api.minecraftservices.com/entitlements/mcstore` | Confirms a Java Edition license |
| Profile | `api.minecraftservices.com/minecraft/profile` | Username and UUID |

## Security notes

- Tokens are held **in memory only** in this version. Nothing is written to disk, so you sign
  in again each time you open the launcher. Persisting refresh tokens would need OS-backed
  secure storage, which is not built yet.
- The access token is passed to the game on its command line, as all launchers do. Other
  programs running as your user can see process command lines, so don't run untrusted software
  while you play.
- Sign-in requests go only to the Microsoft, Xbox, and Minecraft hosts listed above.
