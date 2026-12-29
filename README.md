<div align="center">

<img src="docs/screenshots/mascots.webp" alt="Five I.R.I.S. agents: little planets with faces, each doing its own thing" width="616">

# I.R.I.S.

**Your own team of AI agents, on your own PC.**<br>
Tell them what you need. They do it, and ask before anything risky.

<a href="https://github.com/Joji228/IRIS-Intelligent-Reasoning-Initiative-System/releases/download/v0.4.8/IRIS-Setup-x64-v0.4.8.exe"><img src="https://img.shields.io/badge/Download%20for%20Windows-v0.4.8-8b5cf6?style=for-the-badge" alt="Download for Windows" height="40"></a>
&nbsp;
<a href="https://github.com/Joji228/IRIS-Intelligent-Reasoning-Initiative-System/releases/download/v0.4.8/IRIS-Android-v0.4.8.apk"><img src="https://img.shields.io/badge/Download%20for%20Android-v0.4.8-34d399?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" height="40"></a>

<sub>Windows 10/11 · Android 10+ · Free and open source</sub>

<br>

<img src="docs/screenshots/desktop-chat.webp" alt="An agent answers with a small chart of last month's power use" width="900">

</div>

## What it does

- 🪐 **A team, not one bot.** Iris answers you and hands bigger jobs to specialists. Make a new one with a sentence.
- 🛠️ **Real work.** They search the web, use a browser, edit files, run commands and follow schedules.
- ✋ **You decide.** Risky steps wait for your OK. You choose how much each agent may do alone.
- 🔒 **Private.** Chats, files and keys stay on your PC. Only what an agent needs goes to the AI model you picked.
- 📱 **Everywhere.** On your desktop, and from any browser or phone through your own encrypted relay.
- 🎙️ **By voice.** Call an agent like a friend, in English or Greek.
- ☀️ **Fits your day.** A morning brief, quiet hours, and Gmail and Google Calendar if you connect them.
- 💾 **Easy to undo.** It backs itself up every night, and you can see and edit what each agent remembers.

## See it

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/desktop-working.webp" alt="An agent works through its plan, step by step"><br><b>It shows its plan</b> and ticks it off as it goes.</td>
    <td width="50%"><img src="docs/screenshots/desktop-approval.webp" alt="An agent asks before it restarts a service"><br><b>It asks first</b> when a step could change something.</td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/phone-home.webp" alt="On the phone: all your agents" width="230">
  &nbsp;&nbsp;
  <img src="docs/screenshots/phone-chat.webp" alt="On the phone: an answer with a chart" width="230">
  &nbsp;&nbsp;
  <img src="docs/screenshots/phone-approval.webp" alt="On the phone: approving a step" width="230">
</p>
<p align="center"><sub>The web app on a phone. The Android app adds notifications and hands-free calls. All agents and chats shown are made up.</sub></p>

## Get started

1. **[Download the installer](https://github.com/Joji228/IRIS-Intelligent-Reasoning-Initiative-System/releases/download/v0.4.8/IRIS-Setup-x64-v0.4.8.exe)** and run it. If Windows warns you, choose *More info → Run anyway*: the installer isn't signed yet.
2. **Follow the short setup.** It helps you connect an AI: [DeepSeek](https://platform.deepseek.com/) is the default and costs very little. OpenAI, Gemini, Claude, OpenRouter, local models and others work too.
3. **Say hi to Iris.**

Your agents keep working in the tray when you close the window. Updates take one click.

**Next:** [use it from your phone](docs/REMOTE-ACCESS.md) · [call your agents](docs/VOICE-CALLS.md)

## Is it safe?

Agents can do real things on your PC, so I.R.I.S. is careful by default:

- Commands, installs, payments and lasting changes **ask you first**.
- Agents never see your keys or saved passwords.
- Web pages and emails count as information, not orders. That lowers the risk of an agent being tricked, but can't remove it.
- Opening the app directly over your home network isn't encrypted. The relay is.

The full picture, with its limits, is in [SECURITY.md](SECURITY.md).

## For developers

A Rust engine, a Tauri + Svelte app, a Cloudflare relay and a Kotlin Android app. How it all fits together and how to build it: [docs/DEV.md](docs/DEV.md).

I.R.I.S. stands for *Intelligent Reasoning & Initiative System*. It is young software, used every day, with a few rough edges. [MIT license](LICENSE).
