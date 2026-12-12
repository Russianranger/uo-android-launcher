# Update World · 0.3.0

## Before 0.3.0

Every Memento update ships a complete world in `World/Saves`: accounts, mobiles, items, guilds and chat data. **Pull & compile** updates the server code and keeps your current `Saves`. Your world continues, and the world that shipped with the update is discarded. Nothing in the launcher started from an updated world while keeping accounts.

## Update world

**Realm → Forge the server → Update world**, with **Preserve old accounts** checked by default:

1. Pulls the selected source. **Update world from staged source** uses an imported ZIP instead.
2. Compiles the core and every game script. Like Pull & compile, it keeps `Info` (settings and custom scripts, plus any new settings), `Data` and the server's own `Backups`.
3. Replaces `Saves` with the world shipped in the source, including its newest spawns, decorations and world content.
4. With **Preserve old accounts**, carries every account over: username, password, access level, flags, dates, comments and tags. Without it, the shipped accounts are used unchanged.
5. Backs up the previous `Info`, `Saves` and `Backups` before switching. The backup appears as "Before world update" in **Saves → Your backups**. The previous deployment also stays as `server.previous` until the next build.

Characters, their items and pets, houses, guilds and other world records start over. They remain in the backup, and restoring it returns to that world.

## Why characters are not carried

Memento attaches characters to accounts by serial when it loads them (`Account.LoadMobiles` calls `World.FindMobile`). Serials restart in every world. In the world shipped at `d30bef6`, serial 32300 is an existing mobile. An unchanged `accounts.xml` would attach such unrelated mobiles to old accounts, so Update world removes previous character lists.

An account defined in both worlds keeps the updated world's characters and the previous login details. For example, Admin keeps character 1 of the shipped world. Matching follows Memento: usernames are compared without letter case, and the last duplicate wins.

## Safety

- The previous accounts file is read before anything changes. An unreadable file, a document type declaration or a file over 32 MB stops the update with the world untouched.
- A source without a world save (`Saves/Mobiles/Mobiles.bin` and `Saves/Items/Items.bin`) is refused.
- As with Pull & compile, the client must be stopped, and the server saved and stopped.

## Qualification

- `tests/test_world_update.py` covers:
  - the merge rules, using Memento's shipped accounts file;
  - an update that keeps settings, Backups and logins;
  - refusals that leave a played world untouched;
  - Pull & compile, which still keeps the played world.
- `tests/verify_realm_sources_compile.py` (CI, real Mono) updates a played world to the upstream world at `d30bef6`:
  - the save files must equal the shipped world apart from accounts;
  - Admin keeps character 1 with the previous password;
  - a player whose character serial names a real mobile in the new world keeps the login without a character;
  - the backup holds the previous accounts.
