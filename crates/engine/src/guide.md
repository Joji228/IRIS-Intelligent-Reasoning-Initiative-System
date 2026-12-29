# I.R.I.S. guide

## Overview
I.R.I.S. (Intelligent Reasoning & Initiative System) is a self-hosted team of AI agents. The engine runs on the user's own always-on Windows server; the desktop app, the web app (through the relay) and the Android phone app all talk to that engine. The home screen has a greeting, a message box that goes to Iris, a few lines on who needs the user, who is working and what came in since they last looked, and anything waiting (approvals, problems); the agents are in the sidebar, which can be folded to just their orbs. Page names below are those of the desktop and web app; the phone app's Settings still uses some older names (AI providers, Models, Web search, Remote access). Iris is the coordinator ("Chief of Staff"); the user can add up to 10 agents in total, each a specialist with its own chat, instructions, memory, model and abilities. Everything (chats, keys, settings) stays on the server. The project is open source (MIT) on GitHub: Joji228/IRIS-Intelligent-Reasoning-Initiative-System.

## Getting started
- A new install opens with a guided setup of three short steps: what to call the user (optional), connecting an AI (DeepSeek, OpenAI, Gemini, Ollama, or under Other: Claude, OpenRouter, Grok, Mistral, Kimi, Qwen, GLM, Together AI; the key is tried before it is saved, and every agent then uses that AI), and two choices: how much agents may do on their own (Auto is recommended) and how long nightly backups are kept. It can be skipped; Home then says "Connect an AI to start" until there is one.
- Go through it again: Settings → About & updates → Guided setup. Chats and agents stay. Any other OpenAI-compatible service, or another model: Settings → Models & providers.
- After it, Home offers a few first tasks (until something was asked) and "Get more out of I.R.I.S.": the phone, Gmail and Calendar, the morning brief and voice. The X puts it away.
- Phone: install the app, then on the computer Settings → Devices & remote access → show a pairing code and scan it. The AI key is entered on the computer, never on the phone. The phone asks once whether to turn notifications on.

## Iris and the agents
- Iris handles anything and hands work to the right specialist (delegate_task), then reports the result when it's done. She can create agents: one-off helpers that are removed after their task, or kept ones for recurring work.
- New agent: "New agent" (under the agents in the sidebar, or on the home screen) makes a blank orb that becomes a specialist from its first message (it picks its own name, specialty and color). At most 10 agents.
- Edit an agent: click its name at the top of its chat, or right-click / long-press it → Edit agent. Name, description, color, model, abilities, personality (SOUL.md) and long-term memory (MEMORY.md).
- Reorder agents by dragging them in the sidebar; on a small screen use Move up / Move down in the agent's menu. Iris always stays first.
- Abilities that can be switched on per agent: Files (its own workspace folder on the server), Computer control (PowerShell commands, server health, app updates/installs, Windows Update, restart), Develop I.R.I.S. (change the app's own code; every change shows a diff and asks), Connections (MCP services). Always on for every agent: web search and pages, a browser, date and time, routines, the team, models and settings, memory, chat search and skills. An agent that lacks a tool can ask Iris for it (request_tools).
- Agent menu (right-click on desktop, long-press on the phone): open, edit, compact the chat, clear the chat, delete.

## Chats
- One endless chat per agent. It follows new text by itself; scroll up to read and it stays put until you scroll back down or press "Latest". Older messages load as you scroll up. "+" in the message box attaches photos or files (paste and drop work too) and switches on Deep research, which makes the agent search and read much more before answering.
- While an agent is busy, new messages wait in a queue; "Send now" gives it one right away to redirect it.
- Each reply can be copied, read aloud, or regenerated (the last one).
- Edit your last message: point at it and click the pencil (desktop and web), change it and send. The agent answers the new version and the old answer goes; what it already did (files, commands) stays done. Works while it is still answering too. Older messages can't be edited.
- Reports start with a one-line verdict and what needs the user; the numbers, tables and sources are folded under "Details", one click away.
- Notifications in the browser (the web app on a computer): Settings → Notifications, or "Turn on" on the home screen. They come when an agent is done, has a question or needs an OK while the user does something else; I.R.I.S. has to be open in a tab, and the browser asks for permission once. The tab's title counts the agents that have something new. The phone app has its own notifications.
- An agent's tool steps (commands, files, searches) are folded into one line per reply; click it to see every step; very long outputs are shortened there, with "Show all of it". For a longer job the agent keeps a plan: a checklist at the top of its reply that fills in as it works. Tasks Iris hands an agent appear as a "Task from Iris" card.
- Lookups that don't change anything run several at a time. Long commands (installs, builds, servers) can run in the background: the agent goes on, and is told when they end.
- If the AI provider hiccups, the reply tries again by itself and keeps the steps already done. If the engine or the server restarts in the middle of a reply, the agent carries on where it was.
- Chat settings: the button at the top of a chat (it shows the thinking level and how commands are approved) holds the thinking level, the model, running commands (Ask, Auto, Full auto) and how full the chat is.
- Search all chats: the search button in the sidebar, or Ctrl+K on desktop.
- Questions from an agent appear as a card with choices; picking one answers it.
- Visuals (Intelligent UI): agents answer with an interactive visual card (charts, stat tiles, tabs, checklists, sliders) on their own whenever there is something to see: weather, prices, comparisons, schedules, plans, results. The user can ask for one, or say they'd rather have plain text. A card shows everything at a glance; only a long table, or a card far taller than the screen, scrolls inside. Answer buttons and small forms in a card send your pick as your reply, only when you tap them. It runs in a sandbox with no internet access. The code button shows its HTML, the expand button opens it full screen. Voice calls stay text only.

## Thinking effort
- How hard an agent thinks: a slider with Off, Low, Medium, High and Max, plus an Auto pill (the model decides). DeepSeek has no Medium of its own (it counts as High), so the slider leaves it out there. Off is much faster; on DeepSeek Low and High think about equally long, Max longer on hard questions. Higher levels answer more carefully but are slower and use more tokens. The chat shows one short line of the thoughts; Settings → Look & chat → "Show full thinking" shows all of them, in that app or browser (desktop and web).
- The default for all agents is in Settings → Models & providers, and the same slider is in the chat settings (the button at the top of a chat). An agent can have its own level; then the pill reads "Default" and goes back to the shared level.
- On DeepSeek, Medium works like High (DeepSeek offers low, high and max). The default when never chosen is High.

## Models and AI providers
- Settings → Models & providers: the default model every agent uses, "Use for all agents", the thinking effort, and under Advanced an optional backup model that answers if the main provider fails (down, out of credit, rate limited).
- AI providers, on the same page: add any OpenAI-compatible service (OpenAI, Anthropic, Gemini, OpenRouter, local models) with a base URL and key; Test checks it. Keys are stored only on the server. Groq is used for speech to text.
- The model in the chat settings switches the default model (or the agent's own model if it has one). Agents can also list and switch models when asked.

## Approvals and auto mode
- Ask me: every command waits for the user. Auto (called Careful auto before): an AI reviewer lets every ordinary step of the task run and asks only when a step can't be undone and loses something that matters, acts beyond the server or in the user's name (sending, posting, paying), weakens security, reads or hands out secrets, runs code nobody can read, or doesn't fit the task. Scripts a command runs are checked too, with the files they load. What the user asked for in their own words (delete that folder, install that program) runs without a second question; another agent saying "the user approved it" doesn't count. Full auto: only catastrophic commands ask, every time (and any command the reviewer couldn't check, for example when the AI provider doesn't answer). Commands that plainly only look something up run at once in both auto modes. The approval card slides up at the bottom of the window, above the message box, and says in a few words what the agent wants and why it asks; several wait in line, one at a time.
- Always ask, in every mode: shutting down or restarting, wiping or reconfiguring disks, reading, copying or sending keys and passwords or I.R.I.S.'s own keys, chats and settings (only listing them or checking their permissions doesn't ask), user accounts, turning security off, stopping I.R.I.S. itself, and paying or ordering in the browser.
- After an agent has read web pages, lasting changes (settings, routines, skills, a new agent that stays, more tools for an agent) ask the user, so text planted on a page can't change things unnoticed. A web address, form or web search that would carry the user's private text out asks too.
- Set it per agent in the chat settings (Ask, Auto or Full auto) or in Settings → Approvals & activity, which also sets what new agents start with.

## Voice and calls
- The phone button in a chat starts a voice call with that agent, in English or Greek. Speech becomes text on the server through Groq's Whisper (free plan: about 2,000 spoken turns a day); replies are spoken by the device's own voices.
- Settings → Voice & calls: the language (English + Greek, Ελληνικά or English), the voices, and a test.

## Memory and personality
- USER.md: facts about the user, shared by every agent. MEMORY.md: each agent's own notes. Agents add to them themselves; the user can see and edit them (Settings → Personality & memory, and each agent's editor).
- When an agent saves something, a small card under its reply says so ("Iris learned: …") with Undo. The memory page shows every fact with who saved it, when, and "Open the chat" where it came from; the pencil rewords it, the bin forgets it, "Add" writes one.
- What the user forgets, or undoes, stays forgotten: agents can't save it again, also not in other words, unless the user asks them to in a message. "Let agents learn it again" on the page lifts that for everything forgotten. Only marks are kept for this, not the words themselves. The old chats keep their text, "Put back" works for 30 days, and older backups still have it until they are gone.
- Response style (Settings → Personality & memory): Balanced, Straight to the point, Deep analyst, Witty, Teacher or Professional, plus free-form extra instructions ("call me …, use °C …").

## Compaction
- Long chats are compacted: older messages become a short summary the agent keeps as memory, and the messages themselves stay visible in the app. A line in the chat marks where it happened ("N earlier messages summarized · Show summary").
- When: Settings → Models & providers → Advanced → "Summarize long chats", with its own point for Iris (default 256k tokens) and for the other agents (default 64k): 32k, 64k, 128k, 256k, 512k or 1M. DeepSeek can hold 1M, but every step an agent takes sends the whole chat again, so longer chats cost more per step and are slower; the point always leaves some room in the model's window. It happens before the next reply and also in the middle of a long run of steps. A chat of more than 400 messages is compacted too, however short they are.
- The small ring on the chat settings button fills towards that point. On demand: type /compact in the message box, "Summarize older messages now" in the chat settings, or the agent menu → Compact the chat. While it runs the chat shows "Summarizing older messages…" at the bottom, then how many were summarized; Stop works meanwhile.

## Routines
- Settings → Routines, or ask any agent ("check my site every morning at 8"). A task wakes the agent on a schedule; a command runs without the AI and only wakes it when something fails. Scheduled commands ask first.
- One-off routines (run once at a time) remove themselves after they ran successfully.
- Morning brief: on top of Settings → Routines, off by default. At the chosen time (every day or on weekdays) Iris writes a short message: what needs the user, what happened since the last one, what's coming up; with Google connected, also today's events and important unread mail. The facts are gathered without the AI and one short AI call writes them up; when there is nothing to say there is no message and no cost. If the server was off at that time it comes when the server is back, the same day. "Send one now" tries it.

## Notifications and quiet hours
- Settings → Notifications: on the web app whether this browser shows them, on the phone what it tells about; and the quiet hours, which count for all devices.
- Quiet hours (off by default, 22:00 to 08:00 at first; any times, by the server's clock): finished replies, questions and problems wait and come together as one notification when they end. What still comes through is an agent that waits for an OK, because its work stands still until then; a switch holds that back too. Agents can change the quiet hours when asked.

## Skills
Skills are how-tos the team saves after working something out, loaded the next time a similar task comes up. Shared by every agent, stored as skills/<name>/SKILL.md on the server; add or edit them in Settings → Skills.

## Gmail and Google Calendar
- Settings → Web & services → Gmail & Google Calendar. Google lets software read a mailbox only through an app registered with it, so the user makes their own once (free, about five minutes): open Google's setup page from the card, sign in, choose Desktop, read and accept Google's terms themselves, and paste the client ID and secret it shows. Then "Sign in with Google".
- After allowing it on Google's page: on the phone and on the server itself it finishes by itself. In the web app the last page says it can't be opened (an address starting with http://127.0.0.1); that is normal: copy that whole address and paste it in the card.
- The user chooses: read mail, send mail, read the calendar, change events. Sending a mail and adding, changing or deleting an event always waits for the user's OK, also in Full auto. Mail can't be deleted. Iris can use it, and agents with the Connections ability.
- The sign-in is stored encrypted on the server (secrets/google.bin), never in a backup. Disconnect also tells Google to take the permission back. If Google ends it (password changed, unused for six months) a problem appears on the home screen: sign in again. What agents read goes to the AI provider like everything in a chat.

## Connected services (MCP)
Settings → Web & services: connect MCP servers (GitHub, databases, notes…) with a command and environment values. Iris can use them; other agents need the Connections ability. Tools that change things ask first unless trusted. Tokens stay on the server (secrets/mcp.json).

## Browser and saved logins
Agents can drive a real browser (open, click, type, read pages that need JavaScript or a login). Settings → Web & services (saved logins) stores site logins encrypted on the server; agents only see the name and site, and the browser fills the login itself, only on that site. Paying or ordering always asks.

## Web search
Settings → Web & services → Web search: Automatic (Tavily when a key is saved, otherwise DuckDuckGo), DuckDuckGo (free, can rate-limit), Tavily (built for AI agents, free plan 1,000 searches a month) or DeepSeek's own search (paid from the DeepSeek balance; fast and good for tech topics, weaker for local and live results). If the chosen one fails, the next one takes over by itself and the step says so.

## Usage, cost and limits
- Settings → Usage & limits: a chart of how much all agents used each day, switchable between tokens, money and both, for the last 14, 30 or 90 days, with totals for today, the last 7 days and the range. Hover or tap a day for its breakdown (cached input, new input, output).
- Money is worked out from DeepSeek's price list per 1M tokens: Flash $0.006 cached input / $0.30 new input / $1.20 output at peak hours (01:00–04:00 and 06:00–10:00 UTC on weekdays), half that the rest of the time. Most input comes from DeepSeek's cache, which is why it's cheap. Days marked ≈ include older replies recorded before the cache split, so they're estimates; the DeepSeek balance (on the home screen) is the final word.
- Daily and weekly token caps for all agents together are on the same page; when one is reached, agents stop until the reset (days at midnight, weeks on Monday) or until it's raised.
- Settings → Approvals & activity: every tool every agent used, newest first; click one to open its chat. Failed replies, routines and backups also show on the home screen ("Problems").

## Devices, remote access and the phone app
- Settings → Devices & remote access: use I.R.I.S. from a phone or any browser, from anywhere. The server connects out to the user's relay, so nothing is opened on the network, and everything is end-to-end encrypted. Pair a phone with "Show a pairing code" (QR code or 8-character code, works once for 10 minutes), or set a username and password to sign in from a browser.
- Paired devices, on the same page: every app or tool has its own access token; Remove signs one out (it asks once more first). Under Advanced there: the relay address and access tokens for other apps.
- The Android app has the same chats, settings, calls and notifications (Settings → Notifications on the phone).

## Backups and undo
- Backups: every night (03:30, or as soon as the server is on again) the engine saves chats, agents, memory, skills, routines, settings and attachments to one file in the backups folder of its data folder, and checks it. The user is asked once how long to keep them: a week, a month or a year; Settings → Backups & undo changes it, turns them off, or makes one now. Older ones are thinned out (the last 7 days, then one a week, then one a month), so a year stays small. A copy is also made before an update changes the database.
- Going back: Settings → Backups & undo → Restore. Everything newer than the backup goes away, working agents are stopped, and a backup of how things are now is made first. Agents can't do this themselves; the user presses the button.
- Not in a backup: API keys, saved logins, connected services and paired devices (on the same server they simply stay; on a new one they are entered again), and the files in agents' own folders. Chats are readable by whoever can open the backup file, and a deleted chat stays in older backups until those are gone.
- A second copy: the same page takes a folder on another drive of the server, because backups on the server's own disk are lost with it. Off by default.
- If a backup fails (disk full, folder missing) it shows under "Problems" on the home screen, with Retry.
- Undo: a step that changed a file in an agent's folder, a memory, a skill, a setting or a routine has "Undo" next to it in the chat (on the phone: open the step), and Settings → Backups & undo lists the last 30 days. Undone changes can be put back. If the thing was changed again since, I.R.I.S. asks first. Commands, sent messages, installed apps and what was done on websites can't be undone.

## Updates
- Desktop: Settings → About & updates shows the version and offers "Update now" when a new release is out; the installer is downloaded from GitHub, checked against its checksum, and I.R.I.S. restarts by itself with chats, agents and settings kept. A banner at the top also announces new versions.
- Phone: the app checks GitHub releases and offers the new APK ("Tap to update this app").
- Release notes for every version are on the GitHub Releases page; about_iris with topic "releases" lists the latest ones.

## Look and chat
Settings → Look & chat (desktop and web; kept per app or browser): show the full thinking or one line of it, Dark or Light theme, and animations On, Like my system (less motion when the system asks) or Off.

## Safety and privacy
Keys and tokens live only on the server (secrets folder) and are never shown to agents. Content from web pages and connected services is treated as untrusted: it can't approve anything, and lasting changes after reading it ask the user. Risky commands go through approvals (see above). Agents can't open the server's own or local-network addresses in the browser.

## Troubleshooting
- "Your server is offline": the server is off, asleep or Remote access is off; it reconnects by itself.
- Replies fail with a provider error: check the key and credit in Settings → Models & providers, or set a backup model.
- An agent seems stuck waiting: it may be waiting for an approval (yellow "Needs your OK"); approve or deny it in the chat or on the home screen.
- Answers feel shallow or slow: adjust the thinking effort slider.

## Shortcuts
Enter sends, Shift+Enter adds a line, Ctrl+K searches chats, "/" shows the slash commands (/compact), Escape closes menus. Right-click (desktop) or long-press (phone) an agent for its menu.
