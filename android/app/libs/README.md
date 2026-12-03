# Optional Discord Social SDK (`discord_partner_sdk.aar`)

This binary is kept out of Git. To enable Android Discord Rich Presence:

1. Open your application in the [Discord Developer Portal](https://discord.com/developers/applications) → **Games → Discord Social SDK → Downloads** and download the **C++ SDK** ZIP.
2. Copy `discord_social_sdk/lib/release/discord_partner_sdk.aar` into this directory (`android/app/libs/discord_partner_sdk.aar`).
3. Set your Discord Application ID in `android/local.properties` (gitignored) or pass `-PdiscordAppId=<id>` to Gradle:
   ```properties
   discord.appId=YOUR_DISCORD_APPLICATION_ID
   # Optional: full HTTPS image URL (e.g. https://cdn.discordapp.com/app-assets/<appId>/<assetId>.png)
   discord.largeImage=
   ```

Without the `.aar` or `discord.appId`, the APK builds cleanly with Discord Rich Presence disabled and adds negligible size.
