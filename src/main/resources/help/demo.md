# Demo machines

Demo machines are Linux machines to try Cochall on. You get an account on them from a demo link. It is a demo of Cochall, not a hosting service.

- Pick a distribution under Demo machines, for example **Debian 13**, **Ubuntu 26.04** or **Rocky Linux 10**. You have your own account, with the same name, on each of them, and your own home folder on each.
- It has no internet access. Your home folder and its files are yours until your demo ends: they are kept between visits, and removed, files and all, when the administrator ends your demo or your link runs out.
- Your link works until its own end date: it takes you back to your demo while it runs and starts a new one if it has ended.
- Your home folder has a `README.md`, `servers.csv` and `metrics.json` to try [`/visual`](help:visual) on: `cat README.md`, `cat servers.csv`, `cat metrics.json`. `df -hl` shows several filesystems.
- The AI assistant works here with your recent commands as context, up to 50 questions on a demo account. Try `df -h` and then `? what is using the disk`.

Start with `/visual`, then `df -hl`. [`/help`](help:index) has the rest.
