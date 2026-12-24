# Chats and terminals

Under each host account in the sidebar you work in tabs. A **chat** is a conversation with a persistent shell: the working directory and environment carry over from one command to the next. A **terminal** is a real terminal for programs that cannot work in a chat: editors, pagers, `top`.

- **Chat 1** is there from the start. **+ Chat** or [`/chat`](help:chat) adds another, and each has its own shell. A chat can be closed with its **×**, except the last one.
- **+ Terminal** or [`/terminal`](help:terminal) opens a terminal. Terminals belong to the host account, not to one chat, so every chat on it shows the same terminals. They keep running if you reload the page.
- **Alt+Left** and **Alt+Right** (or **Alt+PageUp** and **Alt+PageDown**, if the arrows are taken on your keyboard) move to the previous or next tab: the chats first, then the terminals, wrapping round at the ends. They work from the command box, the AI panel's box and inside a terminal, and they stop the browser going Back or Forward. See [keyboard shortcuts](help:shortcuts).
- Ctrl+click on **+ Terminal** opens it full screen; see [`/terminal`](help:terminal).
- Name either with [`/title`](help:title) or by double-clicking the tab.
- There are limits on how many of each you can have, because every one is a connection to the host. Closing one makes room.

A terminal is a separate shell on its own connection: it does not share a chat's variables or aliases, and it starts in the directory the chat was in when you opened it.

While the host is on, the **Live** badge at the top disconnects you from this host account: its shells and terminals end, and the panels are dimmed. The badge then says **Connect**. A new command or terminal connects again too. Earlier output stays, but the new shell starts afresh.

The panels are also dimmed when a chat or terminal has lost its connection, or the host stops answering.
