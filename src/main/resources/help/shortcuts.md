# Keyboard shortcuts

| Key | Where | What it does |
| --- | --- | --- |
| Up, Down | command box | recall earlier commands from this tab (they are not stored on the server). Up only recalls when the cursor is on the first line. |
| `/` | command box | open the list of commands |
| Up, Down, Tab | the command list | choose a command, and Tab completes it |
| Tab | command box, on a shell command | complete the word before the cursor the way the host's bash would: command names, file names and, where the host has bash-completion, options and the like. One match is filled in; several fill in what they share and list the rest, and you can click one. Not in restricted mode. |
| Enter | command box | run it (Enter on a half-typed command completes it first) |
| Shift+Enter | command box | a new line |
| Up, Down | the box at the bottom of the AI panel ([`/ai`](help:ai)) | recall the questions you asked earlier in this tab, from here or with `?` in the command box (not stored on the server). Up only recalls when the cursor is on the first line. |
| Enter, Shift+Enter | the box at the bottom of the AI panel ([`/ai`](help:ai)) | send the question, or a new line. `/clear` there starts the conversation again. |
| Esc | command box, help panel | close the command list, or this panel |
| Esc | an assistant's suggested command, while it asks you to confirm | cancel, without running it. Clicking anywhere else cancels too. |
| Ctrl+click (Cmd+click on a Mac) | anywhere in an output panel | fold the panel to its heading, or open it again. Buttons and links still do their own thing. |
| Ctrl+Shift+click | anywhere in an output panel | the same for every output panel in the chat, set to what this one is going to |
| Ctrl+Up | anywhere (also in the command box and the AI panel's box), on the conversation or the Dashboard | go to the top of the output panel above: the top of the panel you are in, if it starts above the screen, and on the next press the one before it. The panel is selected, so [`/pin`](help:pin) and the like act on it. |
| Alt+Left, Alt+Right (or Alt+PageUp, Alt+PageDown) | anywhere on a host account (also in the command box, the AI panel's box and a terminal) | move to the previous or next tab: its chats first, then its terminals, and round again at the end. They are not the browser's Back and Forward here. |
| Ctrl+click | **+ Terminal** | open the terminal full screen (the **Full screen** button in a terminal does the same; Esc leaves). In Chrome and Edge, Ctrl+W then reaches the shell. |
| Ctrl+W | a terminal | the browser closes the tab, which a page cannot stop, so it asks "Leave this page?" first. Answer Stay. |
| Ctrl+Down | the same | go to the bottom of the output panel that runs below the screen, and on the next press the top of the one after it |
| Ctrl+click (Cmd+click on a Mac) | **Run** under a command the assistant suggested ([`/ai`](help:ai)) | run it straight away, without the confirmation |
| click, Enter or Space | a heading in a table, a branch in a tree | sort the table by that column (again to reverse it), or open or close the branch. The heading and the branch arrows can be reached with Tab. |
| double-click | a tab | rename the chat or terminal. Enter keeps the new name, Esc cancels. |

The arrows at the top of this panel go back and forward through the pages you have read.
