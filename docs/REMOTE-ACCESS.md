# Use I.R.I.S. from your phone or any browser

Your phone reaches your PC through a **relay**: a tiny service you put on Cloudflare yourself, for free. Everything that passes through it is end-to-end encrypted. You set it up once, in about 10 minutes.

## 1. Set up the relay

1. Install [Node.js](https://nodejs.org/) and download this repository.
2. In its `relay` folder, sign in to a free Cloudflare account (a browser opens):
   ```bash
   npm install
   npx wrangler login
   ```
3. Make a server key, saved where I.R.I.S. looks for it (PowerShell). The last line shows it, for the next step:
   ```powershell
   New-Item -ItemType Directory -Force "$env:LOCALAPPDATA\dev.iris.desktop\secrets" | Out-Null
   $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
   ($b | ForEach-Object { $_.ToString('x2') }) -join '' | Set-Content "$env:LOCALAPPDATA\dev.iris.desktop\secrets\relay.key" -NoNewline
   Get-Content "$env:LOCALAPPDATA\dev.iris.desktop\secrets\relay.key"
   ```
4. Give the relay the same key and deploy it:
   ```bash
   npx wrangler secret put SERVER_KEY      # paste the key from step 3
   npm run deploy                          # prints https://iris.<your-name>.workers.dev
   ```
5. In I.R.I.S., open **Settings → Devices & remote access**, paste that address and turn it on.

## 2. Pair your devices

- **Any browser:** open your relay address and scan the QR code from **Settings → Devices & remote access**, or type the pairing code. You can also set a username and password there.
- **Android app:** install the APK from the [latest release](https://github.com/Joji228/IRIS-Intelligent-Reasoning-Initiative-System/releases/latest) and scan the same QR code. Allow notifications, and set battery use to *Unrestricted* so they arrive.

Lost a device? Remove it in the same place and it loses access at once.

## Good to know

- **After an update**, run `npm run deploy` in `relay` again (from the new version's files), so the web app is up to date too.
- **At home without a relay:** a browser on your network can open `http://<your PC>:7700`. That connection is **not** encrypted, so use it only on a network you trust.
- **An APK you build yourself** is signed with a different key than the downloads here. Uninstall one before installing the other.
