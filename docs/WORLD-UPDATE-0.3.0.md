# Updating your world · 0.3.0

Memento's [upgrade guide for an existing install](https://uo-memento.com/setup/offline-play/#upgrades-existing-install) says:

1. Archive the old `World` folder as `World_Old`.
2. Download and unzip `Ultima-Memento-Server.zip`.
3. Move the new `World` folder into the install location.
4. Copy from `World_Old` into `World`: the `Backups` folder (optional), the `Info` folder and the `Saves` folder.
5. Run `World.exe` in the new `World` folder.

**Realm → Forge the server → Pull & update world** does the same, automatically:

| Memento step | In the app |
| --- | --- |
| 1. Keep `World_Old` | The previous `Info`, `Saves` and `Backups` are backed up as "Before world update" in **Saves → Your backups**. The whole previous World also stays as `server.previous` until the next update. |
| 2–3. New `World` in place | The selected source is pulled (or the staged ZIP is used), and its `World` is staged. |
| 4. Copy `Backups`, `Info`, `Saves` | `Saves` and `Backups` are copied exactly. `Info` is copied over the release's own `Info`: your settings and scripts replace same-named files, files new in the release stay, and missing literal settings are added so the new scripts compile. `Data` stays the release's. Client files that no imported client can relink are kept. |
| 5. Run `World.exe` | Mono compiles the core and every script first. The new World replaces the old one only when everything compiles. Then press Play. |

`Saves` moves as a whole, so accounts, characters, items, houses and every other world record carry over.

**Preserve old accounts** is checked by default. Unchecking it is the only way to start over in the world the release ships. `Saves` then come from the release, while `Info` and `Backups` still move over, and the previous world is backed up first. The app asks for confirmation.

## Changes from 0.2.22

- `Data` now comes from the release, as in Memento's steps. Earlier versions copied the previous `Data` over the release's, which would silently revert any game data a release changed. Files you placed in `Data` outside a release are no longer carried over; keep custom content in `Info`.
- The pre-update backup is labelled "Before world update".

## Qualification

- `tests/test_world_update.py`:
  - `Saves` stay byte-identical; `Info` settings win and new settings are added; `Backups` are kept;
  - release `Data` replaces local edits, and client assets stay;
  - the previous world is backed up;
  - starting over needs a release world and asks nothing else of the played world.
- `tests/verify_realm_sources_compile.py` (CI, real Mono) updates a fork world at `916d1ec` to upstream `d30bef6`:
  - save records, settings, custom scripts and `Backups` are kept;
  - the release's `Data` (including the new `GumpBounds.bin`) is installed, and a locally edited release file is replaced;
  - starting over installs the shipped upstream world exactly.
