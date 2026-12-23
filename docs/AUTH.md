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

- the environment variable `LICKITY_AZURE_CLIENT_ID`. This works in every build.
- `launcher/local.properties`, key `azure.clientId`. This file is gitignored. The launcher reads it only
  in development runs started with `./gradlew run`, which set the `lickity.dev` property. An installed build
  does not set that property, so it ignores the file. The file is read from the folder the launcher is
  started in. Installed builds use the environment variable instead.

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

- The Minecraft session is held **in memory only**. On Windows the Microsoft refresh token is kept
  in `signin.dpapi` in the data folder, encrypted with DPAPI for the current Windows account, so the
  launcher can sign in again without the browser. Only that account can decrypt it, and it is useless
  on another computer. Sign out and forget removes it. It does not protect against software already
  running as that account. On macOS and Linux nothing is saved, and sign-in is asked for each time.
  Microsoft returns a new refresh token with each refresh; the launcher saves the new one first. The
  game does receive the Minecraft token on its command line, see below.
- Sign-in requests go only to the Microsoft, Xbox, and Minecraft hosts listed above.

### Access-token exposure

- Minecraft receives the access token as the `--accessToken` program argument, as all launchers do.
  Other programs running as your user can see process command lines, so don't run untrusted
  software while you play.
- The launcher leaves out the JVM options that would write the command line, and so the token, to a
  file or to the game's output, and the options that would send it to another host (`-Dminecraft.api.*`). It always sets
  `-XX:+PerfDisableSharedMem`, so the JVM does not write a performance data file, which would hold the command line, and
  `-XX:-CreateCoredumpOnCrash`, so a crash does not write a dump of the process memory, which would hold the token.
  The full list is in [JVM_FLAGS.md](JVM_FLAGS.md#options-the-launcher-removes). It covers the known
  channels only. It is not a complete list of JVM options, and options set in environment variables,
  such as `JDK_JAVA_OPTIONS`, are not filtered.
- A JVM crash report (`hs_err_pid*.log`) in the game folder can contain that command line, and with it the token.
  A replay log (`replay_pid*.log`, including `replay_pid*_compid*.log`) is cleaned the same way, but whether it holds
  the command line has not been checked. The launcher replaces the token in those files with `<redacted>` when a game
  exits, if the launcher window that started it is still open. It also does so when the launcher starts, if no game is
  running from that folder and no other Lickity window is using it. A crash minidump (`hs_err_pid*.mdmp`) holds the whole
  process memory, so the token in it cannot be replaced. The launcher deletes such a dump at the same times. A game that
  outlives its window is therefore not cleaned up when it exits, and it is not cleaned up at the next start while it
  runs. Still, check a crash report before you post it anywhere.
